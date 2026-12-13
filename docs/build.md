# 构建与设计

## 构建

免 Gradle，使用 Android SDK build-tools：

```sh
./build.sh             # build/ZhimeiPrint.apk
./build.sh --install   # root 安装、授予所有文件访问并打开
```

签名密钥默认在 `~/.local/share/zhimei-print/signing.p12`，密码在同目录 `signing-password`；
发布时用同一把钥匙，升级不会签名冲突。可用 `ZHIMEI_PRINT_KEYSTORE` /
`ZHIMEI_PRINT_KEY_PASSWORD_FILE` 覆盖。

## 设计约束

- **[Material 3 Expressive](https://developer.android.com/develop/ui/compose/components/button-group)**
  用原生 View 实现连接式单选按钮组、分组列表和有层次的底部操作区。明暗与主色由独立的配置上下文控制。
- **滚动与核对**：纸单与打印包共用行布局。打印顺序、包内顺序使用可回收列表。一次查询只索引
  每个规范化文件名的最新记录，保留 5 秒时间容差；完成扫描后释放原始 JSON 和核对索引。
- **零第三方 PDF 依赖**：`PdfMerger` 自己解析 xref 表、xref 流与对象流，复制页面资源并重写
  xref；遇到加密、未知过滤器或损坏对象直接失败并退回逐份打印，不静默丢页。
- 交互参考 [Apple HIG](https://developer.apple.com/design/human-interface-guidelines/accessibility)，
  使用 48dp 起的按钮触控区，长按可执行的操作也可点按行尾菜单。多选用顺序编号及可朗读的
  选中状态提示。
- 对照 [WCAG 2.2 AA](https://www.w3.org/TR/WCAG22/) 检查色彩对比和大字重排。使用系统字号，
  尊重关闭动画的设置。

## 1.6.0 性能记录

见[改版方案与真机复测](redesign.md)，包含目录扫描、检索、行绑定与首屏行数的实测范围。

## 1.5.0 性能记录

同一台 Android 真机对比 1.4.0 与 1.5.0，未新增运行库、权限或常驻任务。以下是局部测量，
不能用于推算物理出纸速度。

| 检查项 | 1.4.0 | 1.5.0 |
| --- | ---: | ---: |
| 未打印首屏文字可完整阅读的纸单数 | 4 | 6 |
| 打印包首屏完整包数 | 4 | 8 |
| 134 次文件名与时间匹配，含创建记录集合 | 422.0 ms | 1.315 ms |

首屏对照使用 1216 × 2640、476 dpi、系统字号 0.9 倍，模拟 134 份未打印、134 份已打印和
8 个待处理包。行高随摘要、标识长度和字号变化。

匹配测试在 ART 上构造 2,000 条不同文件名记录，134 个查询一半命中，时间均在可匹配范围内。
每版连续运行 7 次取中位数，不含复制和查询数据库、目录扫描或渲染耗时。旧版逐份遍历每条记录，
新版每次查询只需规范化目标名并查表。
