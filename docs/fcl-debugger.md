# FCL 在线进程调试

管理员可以在运行时的 FCL 终端中调试同一账号下的普通持久化进程。将 42 换成实际 PID，逐条执行。

```fcl
p = process.find(42)
p.pause()
io.println(p.debug())
p.step()
```

单步请求在调用者提交事务后由调度器执行。下一次提交用 `io.println(p.status())` 查看状态。回到 PAUSED 后再执行 `io.println(p.debug())`。结果包含指令位置 pc、下一行 line、调用栈 stack、局部变量 locals、全局变量 globals 和等待类型 waitKind。变量值以字符串展示，可能包含敏感内容。

- `p.runTo(10)` 至少执行一步，下次到达第 10 行时在该行执行前暂停。目标行不可达时可能持续运行，可用 `p.pause()` 取消。
- `p.continue()` 恢复调度。等待中的进程可暂停查看，须先恢复并完成等待才能步进。
- 调试请求保存在进程 continuation 的 cilexec.debug.until 中。命中、手动暂停、等待、程序替换、结束或失败时清除或失效。子进程不会继承请求。
- 不支持交互终端根进程、易失进程或跨账号调试。

## 常驻断点和历史

在同一个已暂停的进程句柄上逐条执行。示例假定第 12 行在循环体内，变量 i 在每轮递增。

```fcl
p.breakIf(12, "i", ">=", 3)
io.println(p.breakpoints())
p.continue()
```

等状态再次为 PAUSED 后，执行 `io.println(p.history())`。再次 `p.continue()` 会在下次条件成立时停下。

| 命令 | 行为 |
| --- | --- |
| p.breakAt(12) | 设置无条件断点。每行保留一个条件，新设置覆盖旧设置，最多 64 行 |
| p.breakIf(12, "i", ">=", 3) | 优先查找局部变量，再查全局变量。缺失或类型不匹配时跳过 |
| p.clearBreak(12) | 删除该行断点 |
| p.breakpoints() | 列出行号、变量、运算符和比较值 |
| p.history() | 按从旧到新返回最近 16 次单步、runTo 或断点导致的暂停，含行号、指令位置、调用深度及变量摘要 |
| p.clearHistory() | 清除历史，保留断点 |

数字与字符串支持 ==、!=、<、<=、>、>=，布尔值仅支持 == 和 !=。条件不会执行表达式。继续后至少执行一步才重新检查断点。常驻断点和历史在目标 continuation 中保存，fork 不继承，exec 替换程序时重置。在线历史仅供查看，不能撤销外部操作。每个作用域最多预览 16 个变量，值最多展示 128 个字符，复杂值显示为 `<object>`。历史可能含敏感数据。

# FCL 离线调试器

使用 Java 25 或更高版本，在项目根目录运行 `mvn package`。将以下内容保存为 `demo.fcl`。

```fcl
func twice(n) {
    x = n + n
    return x
}
answer = twice(21)
```

```sh
java -cp target/cilexec-app.jar com.follarce.fcl.FclDebugger demo.fcl
```

依次输入 `break 3`、`continue`、`vars` 和 `stack`。执行会在返回前停下，此时 x 为 42，调用栈中有 twice。输入 `save`、`quit`，重新启动同一命令，再输入 `load`、`continue`、`vars`，即可看到全局变量 answer 为 42。

| 命令 | 行为 |
| --- | --- |
| break N / clear N | 添加或删除从 1 开始的行断点。单独输入 break 列出断点 |
| break 3 if i >= 2 | 设置条件断点，字符串值用双引号。save 会保存条件，load 可读取旧版存档 |
| back | 恢复上一次 step 或 continue 前的执行状态，保留当前断点配置。最多回退 16 次，load 或退出清空回退记录 |
| step | 执行一次解释器步进，可能进入函数或回到调用处 |
| continue | 执行到下个断点、结束、等待或 10 万步上限。达到上限后可继续 |
| where | 查看指令位置、调用深度和对应源码 |
| vars / stack | 查看局部和全局变量，或函数名及返回地址 |
| save / load | 原子替换或读取源码旁的 `<文件名>.debug.json`，只保留最近一次手动存档 |
| quit | 退出，不自动保存 |

断点按指令的源码行匹配，同一行可能多次停下。存档包含明文变量，请只加载自己生成的可信存档。修改源码后需要重新开始调试。

## 实现范围

入口为 `FclDebugger.main`。每个会话使用 `FclBuiltins.pureRegistry()` 和 `FclRuntime.executeOne`。
存档独立封装源码 SHA-256、断点、是否已在断点停下以及 `FclContinuationCodec` 编码的执行状态。
它不连接 PostgreSQL，不附加到运行中的 PID，也不提供包加载、VFS、IPC 或外部副作用服务。
开发时运行 `mvn -Dtest=FclDebuggerTest test` 可检查函数内恢复和循环断点。
