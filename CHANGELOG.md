# 更新记录

## 1.1.0

首个独立发布版。

- 打开扫描 `Download/知微纸单/YYYY-MM/*.pdf`，未打印/已打印分组，支持多选。
- 逐份 `ACTION_VIEW + content:// + application/pdf` 拉起华为智慧生活
  `PrinterLauncherActivity`；返回后只读 `cv81.db` 的
  `PRINT_RECORD_FILE_ENTITY(NAME, TIME)` 核对，确认出纸才自动弹下一份。
- 对不上保持未打印，给「重新核对 / 标记已打印并继续 / 继续下一份」；支持多选一键
  「标记已打印」和单份行尾「⋯」手动改状态。
- 状态按文件名 + mtime + size 记录；同一单重新渲染后自动回到未打印。共享状态文件
  `.zhimei-print-state.json` 供知微安全清理已打印纸单。
- 设计按 M3 Expressive、Apple HIG、WCAG 2.2 AA 收口；无网络权限、无后台服务、无 FileObserver。
