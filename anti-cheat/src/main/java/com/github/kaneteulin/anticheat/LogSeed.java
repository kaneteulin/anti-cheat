package com.github.kaneteulin.anticheat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;

/**
 * 로그 파일 맨 위의 월드 시드 줄 ("SEED ...", {@link LogCipher#seal} 로 암호화).
 * <p>
 * 서버에는 비밀 키가 없어 내용을 읽을 수 없으므로, 이미 적혀 있는지는 줄 앞의 "SEED " 로만 판단한다.
 */
final class LogSeed {

    private static final byte[] PREFIX = LogCipher.SEALED_PREFIX.getBytes(StandardCharsets.US_ASCII);

    private LogSeed() {
    }

    /** 파일 맨 위에 시드 줄이 이미 있는지 */
    static boolean present(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return Arrays.equals(in.readNBytes(PREFIX.length), PREFIX);
        }
    }

    /**
     * 기존 파일 맨 위에 시드 줄을 넣는다. 기존 내용은 1바이트도 바꾸지 않고, 수정한 시각도 유지한다.
     * 임시 파일에 모두 쓴 뒤 바꿔치기하므로 도중에 실패하거나 서버가 꺼져도 원본은 그대로 남는다.
     */
    static void prepend(Path file, String seedLine) throws IOException {
        FileTime modified = Files.getLastModifiedTime(file);
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                out.write((seedLine + "\n").getBytes(StandardCharsets.US_ASCII));
                Files.copy(file, out);
            }
            Files.setLastModifiedTime(temp, modified);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
