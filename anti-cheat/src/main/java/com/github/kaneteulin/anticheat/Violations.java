package com.github.kaneteulin.anticheat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * 위반 점수 관리와 알림. 처벌은 하지 않는다.
 */
public final class Violations {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("reach", "공격 거리"),
            Map.entry("fly", "비행"),
            Map.entry("jump", "점프 높이/벽타기"),
            Map.entry("nofall", "낙하 피해 무시"),
            Map.entry("fastbreak", "빠른 채굴"),
            Map.entry("nuker", "대량 채굴"),
            Map.entry("autoclicker", "오토클릭"),
            Map.entry("invmove", "인벤토리 이동"),
            Map.entry("criticals", "치명타 조작"),
            Map.entry("wallhit", "벽 너머 공격"),
            Map.entry("wallinteract", "벽 너머 상자"),
            Map.entry("autototem", "자동 토템"),
            Map.entry("invclick", "인벤토리 클릭 속도"),
            Map.entry("fastbow", "활 연사"),
            Map.entry("packetspam", "패킷 과다"),
            Map.entry("timer", "타이머(게임 속도)"),
            Map.entry("speed", "이동 속도"),
            Map.entry("velocity", "넉백 무시"),
            Map.entry("killaura", "킬오라"),
            Map.entry("elytra", "겉날개 비행"),
            Map.entry("phase", "블록 통과"),
            Map.entry("scaffold", "자동 다리 놓기"));

    private final AntiCheatPlugin plugin;
    /** /anticheat alerts 로 알림을 끈 관리자 */
    private final Set<UUID> alertsOff = new HashSet<>();

    Violations(AntiCheatPlugin plugin) {
        this.plugin = plugin;
    }

    ConfigurationSection check(String id) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("checks." + id);
        return section != null ? section : plugin.getConfig().createSection("checks." + id);
    }

    public boolean enabled(String id) {
        return check(id).getBoolean("enabled", true);
    }

    /** 의심 행동 1건 기록 */
    public void flag(Player player, String id, double amount, String detail) {
        if (!enabled(id) || player.hasPermission("anticheat.bypass")) {
            return;
        }

        PlayerData data = plugin.data(player);
        double vl = data.violations.merge(id, amount, Double::sum);
        double threshold = check(id).getDouble("threshold", 1);
        String name = NAMES.getOrDefault(id, id);

        // 오탐 테스트용: 기준 미만이어도 의심 행동을 모두 기록
        if (plugin.getConfig().getBoolean("alerts.log-file", true) && plugin.getConfig().getBoolean("alerts.log-all", true)) {
            log(String.format(Locale.ROOT, "%s - %s [%s] (VL %.1f / 기준 %.1f, 핑 %dms) %s",
                    player.getName(), name, id, vl, threshold, player.getPing(), detail));
        }

        if (vl < threshold) {
            return;
        }

        long now = System.currentTimeMillis();
        long cooldown = (long) (plugin.getConfig().getDouble("alerts.cooldown-seconds", 3) * 1000);
        Long last = data.lastAlert.get(id);
        if (last != null && now - last < cooldown) {
            return;
        }
        data.lastAlert.put(id, now);

        String plain = String.format(Locale.ROOT, "%s - %s (VL %.1f, 핑 %dms) %s",
                player.getName(), name, vl, player.getPing(), detail);

        Component message = Component.text("[AntiCheat] ", NamedTextColor.RED)
                .append(Component.text(player.getName(), NamedTextColor.YELLOW))
                .append(Component.text(" - " + name, NamedTextColor.WHITE))
                .append(Component.text(String.format(Locale.ROOT, " (VL %.1f, 핑 %dms) ", vl, player.getPing()), NamedTextColor.GRAY))
                .append(Component.text(detail, NamedTextColor.DARK_GRAY));

        if (plugin.getConfig().getBoolean("alerts.chat", false)) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.hasPermission("anticheat.alerts") && !alertsOff.contains(online.getUniqueId())) {
                    online.sendMessage(message);
                }
            }
        }
        if (plugin.getConfig().getBoolean("alerts.console", false)) {
            plugin.getLogger().warning(plain);
        }
        if (plugin.getConfig().getBoolean("alerts.log-file", true) && !plugin.getConfig().getBoolean("alerts.log-all", true)) {
            log(plain);
        }
    }

    private LocalDate logDate;

    /** 날짜별 로그 파일: plugins/AntiCheat/logs/violations-2026-11-24.log */
    File logFile(LocalDate date) {
        return new File(plugin.getDataFolder(), "logs/violations-" + date + ".log");
    }

    /** 1초마다 호출: 날짜가 바뀌면(자정) 맨 위에 월드 시드만 적힌 그날의 로그 파일을 바로 만든다 */
    void tickDate() {
        File file = logFile(LocalDate.now());
        try {
            createLogFile(file);
        } catch (IOException | GeneralSecurityException e) {
            plugin.getLogger().log(Level.WARNING, "Failed to create " + file, e);
        }
    }

    /** 로그 파일이 없으면 만들고 맨 위에 월드 시드를 암호화해서 적는다 */
    private void createLogFile(File file) throws IOException, GeneralSecurityException {
        LogCipher logCipher = cipher();
        if (logCipher == null || file.exists()) {
            return;
        }
        String seedLine = logCipher.seal(seedRecord(file, "파일 생성 시 기록"));
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), List.of(seedLine), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        logCipher.startNewFile(); // 실행 중에 파일이 지워졌다가 다시 만들어져도 KEY 줄을 다시 씀
    }

    /**
     * 서버가 켜질 때 한 번 호출: 시드가 없는 예전 로그(날짜별 로그, 옛 violations.log) 맨 위에 시드를 넣는다.
     * 오늘 파일에 이미 있으면, 재시작하면서 월드가 바뀌었는지 알 수 있도록 시드를 한 줄 더 남긴다.
     */
    void recordSeeds() {
        LogCipher logCipher = cipher();
        if (logCipher == null) {
            return;
        }

        List<File> files = new ArrayList<>();
        files.add(new File(plugin.getDataFolder(), "violations.log"));
        File[] daily = new File(plugin.getDataFolder(), "logs").listFiles((dir, name) -> name.endsWith(".log"));
        if (daily != null) {
            files.addAll(List.of(daily));
        }

        File today = logFile(LocalDate.now());
        int added = 0;
        for (File file : files) {
            if (!file.isFile()) {
                continue;
            }
            try {
                if (!LogSeed.present(file.toPath())) {
                    LogSeed.prepend(file.toPath(), logCipher.seal(seedRecord(file, "기존 로그에 나중에 추가")));
                    added++;
                } else if (file.equals(today)) {
                    Files.write(file.toPath(), List.of(logCipher.seal(seedRecord(file, "서버 시작"))),
                            StandardCharsets.UTF_8, StandardOpenOption.APPEND);
                }
            } catch (IOException | GeneralSecurityException e) {
                // 원본은 그대로 남아 있고, 다음에 서버를 켤 때 다시 시도한다
                plugin.getLogger().log(Level.WARNING, "Failed to add world seed to " + file, e);
            }
        }
        if (added > 0) {
            plugin.getLogger().info("기존 로그 " + added + "개의 맨 위에 월드 시드를 암호화해서 추가했습니다.");
        }
    }

    /** 시드 줄의 내용. 언제, 어떤 상황에서, 어느 파일에 적었는지도 함께 남긴다 */
    private static String seedRecord(File file, String reason) {
        String seeds = Bukkit.getWorlds().stream()
                .map(world -> world.getName() + "=" + world.getSeed())
                .collect(Collectors.joining(", "));
        return "# 월드 시드: " + seeds + " (" + reason + ", 기록 시각 " + LocalDateTime.now().format(TIME)
                + ", 파일 " + file.getName() + ")";
    }

    private void log(String line) {
        LocalDateTime now = LocalDateTime.now();
        LocalDate date = now.toLocalDate();
        File file = logFile(date);
        String record = now.format(TIME) + " " + line;
        try {
            // 항상 암호화 (설정으로 끌 수 없음). 암호화할 수 없으면 평문으로 남기지 않음
            LogCipher logCipher = cipher();
            if (logCipher == null) {
                return;
            }
            if (!date.equals(logDate)) {
                logDate = date;
                logCipher.startNewFile(); // 새 날짜 파일에는 해독용 KEY 줄을 다시 씀
            }
            createLogFile(file);
            List<String> lines = logCipher.encrypt(record);
            Files.write(file.toPath(), lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | GeneralSecurityException e) {
            plugin.getLogger().log(Level.WARNING, "Failed to write violations.log", e);
        }
    }

    private LogCipher cipher;
    private boolean cipherFailed;

    private LogCipher cipher() {
        if (cipher == null && !cipherFailed) {
            try (InputStream key = plugin.getResource("log-public.key")) {
                if (key == null) {
                    throw new IOException("log-public.key not found in plugin jar");
                }
                cipher = new LogCipher(key);
            } catch (IOException | GeneralSecurityException e) {
                cipherFailed = true;
                plugin.getLogger().log(Level.SEVERE, "로그 암호화 키를 읽지 못해 violations.log 를 기록하지 않습니다.", e);
            }
        }
        return cipher;
    }

    /** 1초마다: 점수를 조금씩 줄인다 */
    void decay(PlayerData data) {
        double factor = plugin.getConfig().getDouble("decay-per-second", 0.97);
        Iterator<Map.Entry<String, Double>> it = data.violations.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Double> entry = it.next();
            double value = entry.getValue() * factor;
            if (value < 0.05) {
                it.remove();
            } else {
                entry.setValue(value);
            }
        }
    }

    boolean toggleAlerts(UUID uuid) {
        if (alertsOff.remove(uuid)) {
            return true;
        }
        alertsOff.add(uuid);
        return false;
    }

    static String displayName(String id) {
        return NAMES.getOrDefault(id, id);
    }
}
