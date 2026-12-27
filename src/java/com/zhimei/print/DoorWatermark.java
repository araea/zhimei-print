package com.zhimei.print;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 打印 PDF 的「几号门」大字水印：深灰矢量轮廓画在原内容下方，不改原页内容、不栅格化。
 *
 * <p>叉车工按门号送料；雾灯不进本水印，轮眉后段 11 号门、前轮眉前段 21 号门，
 * 其余排序单 4 号门。字形轮廓来自 Noto Sans CJK SC Bold（SIL OFL 1.1）。</p>
 */
final class DoorWatermark {
    private DoorWatermark() {}

    static String doorLabel(String part, boolean delivery) {
        if (delivery) return null;
        String text = part == null ? "" : part.trim();
        if (text.contains("雾灯")) return null;
        if (text.contains("轮眉后段")) return "11号门";
        if (text.contains("前轮眉前段")) return "21号门";
        return "4号门";
    }

    private static final class Glyph {
        final int width;
        final String path;

        Glyph(int width, String path) {
            this.width = width;
            this.path = path;
        }
    }

    private static final String DATA =
            "0|590|M 295 -14 C 446 -14 546 118 546 374 C 546 628 446 754 295 754 C 144 754 44 629 44 374 C 44 118 144 -14 295 -14 Z M 295 101 C 231 101 183 165 183 374 C 183 580 231 641 295 641 C 359 641 406 580 406 374 C 406 165 359 101 295 101 Z\n" +
            "1|590|M 82 0 L 527 0 L 527 120 L 388 120 L 388 741 L 279 741 C 232 711 182 692 107 679 L 107 587 L 242 587 L 242 120 L 82 120 Z\n" +
            "2|590|M 43 0 L 539 0 L 539 124 L 379 124 C 344 124 295 120 257 115 C 392 248 504 392 504 526 C 504 664 411 754 271 754 C 170 754 104 715 35 641 L 117 562 C 154 603 198 638 252 638 C 323 638 363 592 363 519 C 363 404 245 265 43 85 Z\n" +
            "3|590|M 273 -14 C 415 -14 534 64 534 200 C 534 298 470 360 387 383 L 387 388 C 465 419 510 477 510 557 C 510 684 413 754 270 754 C 183 754 112 719 48 664 L 124 573 C 167 614 210 638 263 638 C 326 638 362 604 362 546 C 362 479 318 433 183 433 L 183 327 C 343 327 386 282 386 209 C 386 143 335 106 260 106 C 192 106 139 139 95 182 L 26 89 C 78 30 157 -14 273 -14 Z\n" +
            "4|590|M 337 0 L 474 0 L 474 192 L 562 192 L 562 304 L 474 304 L 474 741 L 297 741 L 21 292 L 21 192 L 337 192 Z M 337 304 L 164 304 L 279 488 C 300 528 320 569 338 609 L 343 609 C 340 565 337 498 337 455 Z\n" +
            "5|590|M 277 -14 C 412 -14 535 81 535 246 C 535 407 432 480 307 480 C 273 480 247 474 218 460 L 232 617 L 501 617 L 501 741 L 105 741 L 85 381 L 152 338 C 196 366 220 376 263 376 C 337 376 388 328 388 242 C 388 155 334 106 257 106 C 189 106 136 140 94 181 L 26 87 C 82 32 159 -14 277 -14 Z\n" +
            "6|590|M 316 -14 C 442 -14 548 82 548 234 C 548 392 459 466 335 466 C 288 466 225 438 184 388 C 191 572 260 636 346 636 C 388 636 433 611 459 582 L 537 670 C 493 716 427 754 336 754 C 187 754 50 636 50 360 C 50 100 176 -14 316 -14 Z M 187 284 C 224 340 269 362 308 362 C 372 362 414 322 414 234 C 414 144 369 97 313 97 C 251 97 201 149 187 284 Z\n" +
            "7|590|M 186 0 L 334 0 C 347 289 370 441 542 651 L 542 741 L 50 741 L 50 617 L 383 617 C 242 421 199 257 186 0 Z\n" +
            "8|590|M 295 -14 C 444 -14 544 72 544 184 C 544 285 488 345 419 382 L 419 387 C 467 422 514 483 514 556 C 514 674 430 753 299 753 C 170 753 76 677 76 557 C 76 479 117 423 174 382 L 174 377 C 105 341 47 279 47 184 C 47 68 152 -14 295 -14 Z M 341 423 C 264 454 206 488 206 557 C 206 617 246 650 296 650 C 358 650 394 607 394 547 C 394 503 377 460 341 423 Z M 298 90 C 229 90 174 133 174 200 C 174 256 202 305 242 338 C 338 297 407 266 407 189 C 407 125 361 90 298 90 Z\n" +
            "9|590|M 255 -14 C 402 -14 539 107 539 387 C 539 644 414 754 273 754 C 146 754 40 659 40 507 C 40 350 128 274 252 274 C 302 274 365 304 404 354 C 397 169 329 106 247 106 C 203 106 157 129 130 159 L 52 70 C 96 25 163 -14 255 -14 Z M 402 459 C 366 401 320 379 280 379 C 216 379 175 420 175 507 C 175 598 220 643 275 643 C 338 643 389 593 402 459 Z\n" +
            "号|1000|M 292 710 L 700 710 L 700 617 L 292 617 Z M 172 815 L 172 513 L 828 513 L 828 815 Z M 53 450 L 53 342 L 241 342 C 221 276 197 207 176 158 L 689 158 C 676 86 661 46 642 32 C 629 24 616 23 594 23 C 563 23 489 24 422 30 C 444 -2 462 -50 464 -84 C 533 -88 599 -87 637 -85 C 684 -82 717 -75 747 -47 C 783 -13 807 62 827 217 C 830 233 833 267 833 267 L 352 267 L 376 342 L 943 342 L 943 450 Z\n" +
            "门|1000|M 110 795 C 161 734 225 651 253 598 L 351 669 C 321 721 253 799 202 856 Z M 80 628 L 80 -88 L 203 -88 L 203 628 Z M 365 817 L 365 702 L 802 702 L 802 48 C 802 28 795 22 776 22 C 756 21 687 21 628 24 C 645 -6 663 -57 669 -89 C 762 -90 825 -88 867 -69 C 909 -50 924 -19 924 46 L 924 817 Z\n";

    private static final Map<Character, Glyph> GLYPHS = load();

    private static Map<Character, Glyph> load() {
        Map<Character, Glyph> map = new HashMap<>();
        for (String entry : DATA.split("\n")) {
            String[] parts = entry.split("\\|", 3);
            map.put(parts[0].charAt(0), new Glyph(Integer.parseInt(parts[1]), parts[2]));
        }
        return map;
    }

    /**
     * 生成一页的水印内容流：以页面中心旋转 32° 的 0.55 深灰大字，只含路径与填色，
     * 不引用字体或额外资源。水印画在原页内容流之前（底层），原文字与条码始终在最上层，
     * 不会被水印遮挡。
     */
    /** 同一门号、同一页面尺寸的水印内容流完全相同：缓存后合并 200 份只需生成几种。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, byte[]> CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    static byte[] content(String door, double boxX, double boxY, double width, double height) {
        if (door == null || door.isEmpty() || width <= 0 || height <= 0) return null;
        String cacheKey = door + '|' + boxX + '|' + boxY + '|' + width + '|' + height;
        byte[] cached = CACHE.get(cacheKey);
        if (cached != null) return cached;
        byte[] built = buildContent(door, boxX, boxY, width, height);
        if (built != null) {
            if (CACHE.size() > 64) CACHE.clear();
            CACHE.putIfAbsent(cacheKey, built);
        }
        return built;
    }

    private static byte[] buildContent(String door, double boxX, double boxY, double width,
                                       double height) {
        int units = 0;
        for (int i = 0; i < door.length(); i++) {
            Glyph glyph = GLYPHS.get(door.charAt(i));
            if (glyph == null) return null;
            units += glyph.width;
        }
        if (units <= 0) return null;
        double size = Math.min(190.0, 505.0 / (units / 1000.0));
        double scale = size / 1000.0;
        double angle = Math.toRadians(32);
        double a = scale * Math.cos(angle);
        double b = scale * Math.sin(angle);
        double cx = boxX + width / 2.0;
        double cy = boxY + height / 2.0;
        StringBuilder ops = new StringBuilder(4096);
        ops.append("q\n0.55 g\n")
                .append(number(a)).append(' ').append(number(b)).append(' ')
                .append(number(-b)).append(' ').append(number(a)).append(' ')
                .append(number(cx)).append(' ').append(number(cy)).append(" cm\n");
        int cursor = -units / 2;
        for (int i = 0; i < door.length(); i++) {
            Glyph glyph = GLYPHS.get(door.charAt(i));
            String[] tokens = glyph.path.split("\\s+");
            for (int j = 0; j < tokens.length; ) {
                String command = tokens[j++];
                if ("Z".equals(command)) {
                    ops.append("h\n");
                    continue;
                }
                int coords = "C".equals(command) ? 6 : 2;
                for (int k = 0; k < coords; k += 2) {
                    int x = Integer.parseInt(tokens[j++]) + cursor;
                    int y = Integer.parseInt(tokens[j++]) - 400;
                    ops.append(x).append(' ').append(y).append(' ');
                }
                ops.append("C".equals(command) ? "c\n" : "M".equals(command) ? "m\n" : "l\n");
            }
            cursor += glyph.width;
        }
        ops.append("f\nQ\n");
        return ops.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static String number(double value) {
        String text = String.format(Locale.ROOT, "%.4f", value);
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '0') end--;
        if (end > 0 && text.charAt(end - 1) == '.') end--;
        return end <= 0 ? "0" : text.substring(0, end);
    }
}
