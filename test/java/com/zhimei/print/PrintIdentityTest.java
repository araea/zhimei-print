package com.zhimei.print;

import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** 纯 JVM 回归：内容指纹与版本判定规则，不依赖 Android SDK。 */
public final class PrintIdentityTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testDigest();
        testVersionRules();
        testUpdatedAfterPrintCopy();
        System.out.println("OK " + checks + " checks");
    }

    private static void testDigest() throws Exception {
        Path dir = Files.createTempDirectory("zhimei-digest-test");
        File file = dir.resolve("sample.pdf").toFile();
        Files.writeString(file.toPath(), "abc");
        eq("sha256 base64", "ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=",
                PrintDigest.sha256(file));
        Files.writeString(file.toPath(), "abd");
        assertTrue("changed bytes change digest",
                !"ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=".equals(PrintDigest.sha256(file)));
        Files.writeString(file.toPath(), "abc");
        eq("same bytes same digest", "ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=",
                PrintDigest.sha256(file));
    }

    private static void testVersionRules() {
        assertTrue("same metadata matches", PrintVersion.sameMetadata(100, 200, 100, 200));
        assertTrue("mtime mismatch rejected", !PrintVersion.sameMetadata(100, 200, 101, 200));
        assertTrue("size mismatch rejected", !PrintVersion.sameMetadata(100, 200, 100, 201));
        assertTrue("content fingerprint matches",
                PrintVersion.sameContent("abc", "abc"));
        assertTrue("empty fingerprint never matches",
                !PrintVersion.sameContent("", ""));
        assertTrue("different fingerprint rejected",
                !PrintVersion.sameContent("abc", "abd"));

        JSONObject printed = new JSONObject()
                .put("printed_at", 123L).put("manual_unprinted", false)
                .put("mtime", 10L).put("size", 20L)
                .put("sha256", "hash-old");
        assertTrue("printed entry recognized", PrintVersion.wasPrinted(printed));
        eq("saved hash", "hash-old", PrintVersion.savedHash(printed));

        JSONObject manual = new JSONObject()
                .put("printed_at", 123L).put("manual_unprinted", true);
        assertTrue("manual unprinted not recognized", !PrintVersion.wasPrinted(manual));

        JSONObject unprinted = new JSONObject()
                .put("printed_at", 0L).put("manual_unprinted", false);
        assertTrue("zero printed not recognized", !PrintVersion.wasPrinted(unprinted));
        assertTrue("null entry not recognized", !PrintVersion.wasPrinted(null));
    }

    private static void testUpdatedAfterPrintCopy() throws Exception {
        Path dir = Files.createTempDirectory("zhimei-version-test");
        File file = dir.resolve("物产-看板件配送单-6608181454BD7-RLN261218856022-001.pdf").toFile();
        Files.writeString(file.toPath(), "pdf");
        JSONObject meta = new JSONObject()
                .put("kind", "delivery").put("supplier", "物产")
                .put("part", "左翼子板盖板").put("board", "RLN261218856022")
                .put("delivery_no", "RLN261218856022-001")
                .put("created", 1797562297L);
        Paper paper = Paper.from(file, "2026-12", meta);
        if (paper == null) throw new AssertionError("paper parse failed");
        paper.printed = true;
        paper.printedAt = 1797564890984L;
        paper.contentVerified = true;
        assertTrue("spoken explains content match",
                paper.spoken().contains("内容与已打印版本一致"));

        Paper changed = paper.copyForScan();
        assertTrue("copy resets scan flags", !changed.contentVerified && !changed.updatedAfterPrint);
        changed.printed = false;
        changed.printedAt = 0;
        changed.updatedAfterPrint = true;
        changed.previousPrintedAt = 1797564890984L;
        assertTrue("spoken explains changed version",
                changed.spoken().contains("文件已重新生成"));
        assertTrue("previous print time shown",
                changed.previousPrintedLabel().startsWith("12-18 "));
    }

    private static void eq(String label, Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }

    private static void assertTrue(String label, boolean value) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
}
