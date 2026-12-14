# 与知微的约定

App 在纸单根目录写 `.zhimei-print-state.json`（不是 PDF 副本），知微只读它来决定哪些旧
文件可以清理：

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
      "source": "manual",
      "manual_unprinted": false,
      "pinned_until": 0
    }
  }
}
```

## 状态与任务

- 保持共享状态版本 1。知微清理读取的字段仍为 `mtime`、`size`、`printed_at`、`pinned_until` 和 `source`。未打印或手动撤销时 `printed_at=0`。已确认、大小时间一致且超过保留期等清理条件才可删除。
- 准备完毕后写入 `attempt` 和 30 分钟的 `pinned_until`。重试以旧任务编号核对占用，再换成新编号。只有当前持有该成员的任务可以解除占用或写入确认。人工改动会清除该成员的旧占用。
- 出纸由人确认，`source=manual`，`printed_at` 是确认时间。通过任务确认时附加 `confirmed_attempt`、`route` 和可选的 `printer` 备注。旧版 `source=cv81` 保留。备注写在共享目录，不要填敏感信息。
- `packs` 存包文件的版本和占用信息。列表按成员计算进度。确认时逐项比对当前版本、任务编号和源文件 SHA-256，跳过已更新、已手动处理或丢失的成员。按包内顺序补打时只选当前的未打印成员。
- 单份、现场合并及整包共用私有目录 `files/attempts/`，每次一份 `知微-<UUID>.pdf` 和一份 `.pdf.json` 清单。新任务不复用名字，重试复制原快照。完成或放弃即清理，扫描时回收超过 48 小时的任务与超过一小时的孤立 PDF。共享目录不增加 PDF 副本。
- 共享状态用同目录临时文件同步落盘并重命名，失败保留原文件。状态损坏或版本未知时停止写入。多个目录存在同名纸单时停止扫描，避免共用同一状态键。并发控制范围为本机应用进程，未提供多手机分布式锁。

## 只读索引

知微另写 `.zhimei-paper-index.json`（App 从不改它），按文件名收录
`kind / supplier / part / seq / board / outbound / direction / created / summary`。

文件名已经能认出大部分信息；索引补上出单时间、方向与一句话摘要，并让老名字的纸单也能显示
供应商与第几序。索引缺失、版本不认识或 JSON 损坏时，App 只从文件名回退，不影响扫描与打印。
