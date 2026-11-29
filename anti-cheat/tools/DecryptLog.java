import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * 암호화된 violations.log 해독 도구.
 *
 * 사용법: java DecryptLog.java <로그 파일 또는 logs 폴더> <비밀 키 파일> [출력 파일]
 * (폴더를 주면 안의 .log 파일을 모두 해독, 출력 파일을 주지 않으면 화면에 출력)
 */
public class DecryptLog {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("사용법: java DecryptLog.java <violations.log> <비밀 키 파일> [출력 파일]");
            System.exit(1);
        }

        String keyText = Files.readString(Path.of(args[1])).replaceAll("\\s", "");
        PrivateKey privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(keyText)));

        PrintStream out = args.length >= 3
                ? new PrintStream(Files.newOutputStream(Path.of(args[2])), true, StandardCharsets.UTF_8)
                : new PrintStream(System.out, true, StandardCharsets.UTF_8);

        // 폴더를 주면 그 안의 .log 파일을 날짜 순서대로 모두 해독
        Path input = Path.of(args[0]);
        java.util.List<Path> files = new java.util.ArrayList<>();
        if (Files.isDirectory(input)) {
            try (var stream = Files.list(input)) {
                stream.filter(p -> p.toString().endsWith(".log")).sorted().forEach(files::add);
            }
        } else {
            files.add(input);
        }

        int failed = 0;
        for (Path file : files) {
            if (files.size() > 1) {
                out.println("=== " + file.getFileName() + " ===");
            }
            failed += decrypt(file, privateKey, out);
        }

        if (failed > 0) {
            System.err.println(failed + "줄을 해독하지 못했습니다 (다른 키로 암호화되었거나 파일이 손상됨).");
        }
    }

    private static int decrypt(Path file, PrivateKey privateKey, PrintStream out) throws Exception {
        SecretKey session = null;
        int lineNumber = 0, failed = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            lineNumber++;
            try {
                if (line.startsWith("SEED ")) {
                    // 월드 시드: 자기 키를 함께 담은 줄이라 KEY 줄(session)과 관계없음
                    String[] parts = line.split(" ");
                    if (parts.length != 3) {
                        throw new IllegalStateException("SEED 줄의 형식이 잘못됨");
                    }
                    out.println(decryptText(unlockKey(parts[1], privateKey), parts[2]));
                } else if (line.startsWith("KEY ")) {
                    session = unlockKey(line.substring(4), privateKey);
                } else if (line.startsWith("LOG ")) {
                    if (session == null) {
                        throw new IllegalStateException("KEY 줄이 없음");
                    }
                    out.println(decryptText(session, line.substring(4)));
                } else if (!line.isBlank()) {
                    out.println(line); // 암호화 전 버전의 평문 기록
                }
            } catch (Exception e) {
                failed++;
                out.println("[" + lineNumber + "번째 줄 해독 실패: " + e.getMessage() + "]");
            }
        }
        return failed;
    }

    private static SecretKey unlockKey(String base64, PrivateKey privateKey) throws Exception {
        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsa.init(Cipher.DECRYPT_MODE, privateKey);
        return new SecretKeySpec(rsa.doFinal(Base64.getDecoder().decode(base64)), "AES");
    }

    private static String decryptText(SecretKey key, String base64) throws Exception {
        byte[] data = Base64.getDecoder().decode(base64);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOf(data, 12)));
        return new String(aes.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
    }
}
