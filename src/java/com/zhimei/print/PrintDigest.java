package com.zhimei.print;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 纸单内容指纹：按字节读取本地 PDF，输出 SHA-256 的 Base64（无换行）。
 *
 * <p>与私有任务清单共用同一格式，也写进共享状态的可选字段 {@code sha256}。
 * 打印状态不再只靠文件修改时间与大小判断版本：文件被同一内容重写、时间被
 * 同步工具改回旧值或跨设备恢复后，只要内容指纹一致，就仍是同一份已打印纸单。</p>
 */
final class PrintDigest {
    private static final int BUFFER = 32768;

    private PrintDigest() {}

    static String sha256(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception error) {
            throw new IOException("SHA-256 不可用", error);
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[BUFFER];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return Base64.getEncoder().encodeToString(digest.digest());
    }
}
