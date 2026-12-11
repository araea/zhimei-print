# 知微打印（Zhimei Print）

配套 [GLES 纸单自动打印](https://github.com/araea/acumen/blob/master/docs/print.md) 的轻量 Android App。它只做四件事：

1. 打开时扫描 `Download/知微纸单/YYYY-MM/*.pdf`，读文件名与只读索引
   `.zhimei-paper-index.json`，认出供应商、部位、第几序、看板、出库单与出单时间；
2. 用 root 只读 `com.huawei.smarthome` 的 `cv81.db`，按 `NAME + TIME` 核对是不是真的出纸；
3. 多选时把纸单**按出单顺序合并成一份 PDF**，保留原始页面的矢量文字、条码与图片，
   不栅格化；华为预览里只需要点一次「开始打印」；
4. 合并任务用文件名在 `cv81.db` 里核对，返回后一次把整批记为已打印；App 被杀掉或
   隔一段时间回来，也能从「上次合并打印」横幅补核对。

不想合并时，在打印顺序弹层关掉「合并为一份 PDF」，仍可逐份预览、返回后核对并自动弹下一份。
没有 Service、没有 FileObserver、没有网络权限；关掉 App 就不再做事。打印协议、云连接和预览都由华为 App 完成。

## 安装

发布包里的 `ZhimeiPrint-<版本>.apk` 可直接安装（[最新 Release](https://github.com/araea/zhimei-print/releases/latest)）。需要：

- Android 8.0+（`minSdk 26`）；
- 华为智慧生活 17+（包含 `com.huawei.smarthome.activity.PrinterLauncherActivity`）；
- 「所有文件访问」权限：首次打开会尝试用 root 自动授予，失败时按页面提示到系统设置打开；
- root（KernelSU / Magisk / BakuSU 等）：首次扫描 `cv81.db` 时在 root 管理器里允许「知微打印」；
  没有 root 仍可打印，但出纸状态只能手动标记。

root 只在读打印记录、自动授权文件访问时调用；数据库复制到 App 私有缓存后由系统 SQLite 只读打开，
不直接锁华为正在写的库。

## 使用

- 未打印列表按真实出单时间从早到晚排；每行写着「第 12 序 · 美辰 · 雾灯」、看板、摘要与
  出库单，右侧是出单时间。排序单与配送单各有色标。
- 勾选后左侧圆圈变成 1、2、3…… 的打印序号；底栏直接写「第 1 份是谁」，点一下展开完整
  打印顺序。「全部打印」也会先展开顺序核对，再开始。
- 多选默认**合并为一份 PDF**：按出单顺序把每份纸单的每一页搬进新 PDF，保留 A4 尺寸、
  旋转、透明组与字体；华为预览只打开一次，点一次「开始打印」整批出纸。合并是纯矢量搬运，
  不截图、不重画，条码和文字仍然清晰。
- 合并完成后弹一次「已合并 N 页 · X KB」；返回 App 后轮询 `cv81.db`，确认合并文件名对应的
  记录不早于任务创建时间，才把整批写为已打印。对不上会停住，合并文件留在 App 私有缓存，
  可重新核对、整批手动标记或结束（保持未打印）。
- App 被杀掉/重启后，未核对的合并任务会以「上次合并打印 · N 份 · P 页 · 等待核对」横幅出现；
  点「核对」查 `cv81.db`，点「放弃」清掉任务并保持未打印。
- 关掉合并开关则恢复逐份模式：一次只打开一份华为打印预览；用户点「开始打印」返回后，
  App 核对、写已打印，并自动拉起下一份。打印中底栏显示进度，可随时结束。
- 核对不上时停住并保持未打印，可「重新核对 / 标记已打印并继续 / 继续下一份（保持未打印）」，
  弹层里会写出当前是哪一张单。
- 点行尾「⋯」或长按打开详情：看板与出库单点按复制，系统 `PdfRenderer` 画出第一页预览并
  标出总页数；新增方向、文件大小、落盘位置与索引诊断。
- 选中多份后点「标记已打印」可以批量手动改状态（只改状态、不出纸）；单份也可以在详情里改。
- 同一单重新渲染后 mtime 变化，旧状态自动失效，回到未打印。

## 设计约束

- **M3 Expressive**：大标题、tonal surface、28dp 大圆角、填充/tonal 按钮、分段控件、底部操作区；
  固定纸墨色板，避免动态取色导致对比度漂移。
- **零第三方 PDF 依赖**：`PdfMerger` 自己解析 xref 表/xref 流/对象流，复制页面资源并重写
  xref；遇到加密、未知过滤器或损坏对象直接失败并退回逐份打印，不静默丢页。
- **Apple HIG**：单一主操作、48dp 以上触控区、明确的不可逆动作文案、可预测的返回；
  隐藏手势之外另有行尾「⋯」入口。
- **WCAG 2.2 AA**：正文对比度 ≥ 4.5:1、大字/图形 ≥ 3:1；状态同时有文字和图标；所有图标按钮
  有 contentDescription；列表行有完整朗读文本；系统字体缩放与「移除动画」都尊重。

## 构建

免 Gradle，使用 Android SDK build-tools：

```sh
./build.sh             # build/ZhimeiPrint.apk
./build.sh --install   # root 安装、授予所有文件访问并打开
```

签名密钥默认在 `~/.local/share/zhimei-print/signing.p12`，密码在同目录 `signing-password`；
发布时用同一把钥匙，升级不会签名冲突。可用 `ZHIMEI_PRINT_KEYSTORE` /
`ZHIMEI_PRINT_KEY_PASSWORD_FILE` 覆盖。

## 共享状态

App 在纸单根目录写 `.zhimei-print-state.json`（不是 PDF 副本），知微只读它来决定哪些旧文件
可以清理：

```json
{
  "version": 1,
  "files": {
    "美辰-雾灯-第12序-看板RLN261210662376-出库单PDO1261210009573.pdf": {
      "order": "RLN261210662376",
      "kind": "排序单",
      "mtime": 1796878155000,
      "size": 35775,
      "printed_at": 1796878300000,
      "source": "cv81",
      "manual_unprinted": false,
      "pinned_until": 0
    }
  }
}
```

- 合并任务只存在 App 私有目录（`files/merged/` + `files/merge-jobs.json`），不往纸单目录
  写副本；任务最多保留 48 小时，孤儿缓存 1 小时后清理；
- `printed_at > 0` 且 `mtime/size` 与磁盘一致，知微才会在超过 `pdf_keep_days` 后删；
- `manual_unprinted=true` 或没有记录时永远保留；
- 打印预览期间写 `pinned_until`，知微清理先放过这一份；
- 文件 mtime 变了，旧状态自动失效。

### 只读索引

知微另写 `.zhimei-paper-index.json`（App 从不改它），按文件名收录
`kind / supplier / part / seq / board / outbound / direction / created / summary`。
文件名已经能认出大部分信息；索引补上出单时间、方向与一句话摘要，并让老名字的纸单也能显示
供应商与第几序。索引缺失、版本不认识或 JSON 损坏时，App 只从文件名回退，不影响扫描与打印。
