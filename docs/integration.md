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
      "source": "cv81",
      "manual_unprinted": false,
      "pinned_until": 0
    }
  }
}
```

规则：

- 知微生成的打印包在 `知微纸单/打印包/`，成员清单在 `.zhimei-paper-index.json` 的 `packs`
  里；App 只读，不复制包文件。
- App 现场合并的任务只存在私有目录（`files/merged/` + `files/merge-jobs.json`），不往
  纸单目录写副本；任务最多保留 48 小时，孤儿缓存 1 小时后清理。
- 状态文件里的 `packs` 只记预览 pin 与已验证状态，供知微清理时放过正在打印的包。
- `printed_at > 0` 且 `mtime/size` 与磁盘一致，知微才会在超过 `pdf_keep_days` 后删。
- `manual_unprinted=true` 或没有记录时永远保留。
- 打印预览期间写 `pinned_until`，知微清理先放过这一份。
- 文件 `mtime` 变了，旧状态自动失效。

## 只读索引

知微另写 `.zhimei-paper-index.json`（App 从不改它），按文件名收录
`kind / supplier / part / seq / board / outbound / direction / created / summary`。

文件名已经能认出大部分信息；索引补上出单时间、方向与一句话摘要，并让老名字的纸单也能显示
供应商与第几序。索引缺失、版本不认识或 JSON 损坏时，App 只从文件名回退，不影响扫描与打印。
