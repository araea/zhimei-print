#!/usr/bin/env bash
# 纯 JVM 回归：班次边界与已打印分组模型，不依赖 Android SDK。
set -euo pipefail
cd "$(dirname "$0")"
OUT="build-test"
rm -rf "$OUT"
mkdir -p "$OUT"
javac --release 17 -encoding UTF-8 -d "$OUT" \
    test/stub/org/json/JSONObject.java \
    test/stub/org/json/JSONArray.java \
    src/java/com/zhimei/print/ShiftCalendar.java \
    src/java/com/zhimei/print/Festival.java \
    src/java/com/zhimei/print/Paper.java \
    src/java/com/zhimei/print/PrintPack.java \
    src/java/com/zhimei/print/SnapshotCodec.java \
    test/java/com/zhimei/print/FestivalTest.java \
    test/java/com/zhimei/print/SnapshotCodecTest.java \
    src/java/com/zhimei/print/PdfMerger.java \
    src/java/com/zhimei/print/DoorWatermark.java \
    test/java/com/zhimei/print/DoorWatermarkTest.java \
    test/java/com/zhimei/print/PrintCopiesTest.java \
    src/java/com/zhimei/print/BulkSelection.java \
    src/java/com/zhimei/print/PrintedFeed.java \
    src/java/com/zhimei/print/PrintDigest.java \
    src/java/com/zhimei/print/PrintVersion.java \
    src/java/com/zhimei/print/PagerMath.java \
    test/java/com/zhimei/print/PageGestureTest.java \
    test/java/com/zhimei/print/ShiftAndFeedTest.java \
    test/java/com/zhimei/print/PrintIdentityTest.java \
    test/java/com/zhimei/print/ParallelMergeTest.java
java -cp "$OUT" com.zhimei.print.ShiftAndFeedTest
java -cp "$OUT" com.zhimei.print.PrintIdentityTest
java -cp "$OUT" com.zhimei.print.DoorWatermarkTest
java -cp "$OUT" com.zhimei.print.PrintCopiesTest
java -cp "$OUT" com.zhimei.print.PageGestureTest
java -cp "$OUT" com.zhimei.print.ParallelMergeTest
java -cp "$OUT" com.zhimei.print.FestivalTest
java -cp "$OUT" com.zhimei.print.SnapshotCodecTest
