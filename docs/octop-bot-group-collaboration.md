# Octop Bot 群聊协作设计：派活协议与结构化 Goal

> 状态：已定稿（2026-12-02），§9 的 Q1–Q6 均按建议执行。本文是 [任务执行设计](octop-bot-task-execution.md) §9.3、§12 T5「Chief 调度层」在群聊里的落地方案，也回答该文 §13 Q6 的群聊部分。私聊任务（`bot_tasks`）不在本文范围。

## 0. 结论先行

1. **Bot 回复里写 `@名字` 不再叫人干活。** 派活只能通过新工具 `group_delegate` 发起，正文里的 `@` 只渲染成头像链接。这能根除「谢谢 @写手」这类顺带一提把人叫醒、白花积分的情况。用户自己发的 `@` 行为不变。
2. **派活变成数据库里的一条记录，由程序调度，不靠模型记得。** 新表 `bot_group_calls` 记录谁派给谁、派了什么、结果是哪条消息。同一批派出的活并行执行，全部交回后只叫醒发起人一次，发起人可以看完结果再派下一批。现在的管理员只能在最后写一次汇总，做不了「先调研、再写稿」这种两步协作。
3. **协作有三道刹车：总次数上限、等待成环检查、无进展暂停。** 用户每发一条消息，Bot 之间最多来回 8 次（群设置里可调 1–10）。派活前检查会不会互相等待，会就拒绝。连续 3 次没有实际进展（群文件没变、Goal 没变、回复和之前一样）就暂停，群里出现「继续」按钮。
4. **Goal 从「标题 + 一段证据」升级为「每项任务写明交付物和验收方法」。** 阶段仍按顺序推进；每个阶段下可以有多项任务，分给不同成员同时做。每项任务列出要交付的文件，以及至少一条程序能检查的验收项：文件能打开、章节齐全、表格有指定列。管理员保存 Goal 时由程序校验，不合格就返回固定的问题代码，让管理员改。
5. **验收先由程序做，再由人做。** 成员交回后，程序先跑自动检查，不通过就直接退回原成员修改，最多 2 轮，不叫醒管理员。需要审查的任务交给指定的审查成员，审查成员必须给出「通过 / 不通过 + 问题清单」。全部通过后管理员才能验收这个阶段。
6. **Goal 用工具保存，不再解析回复末尾的 JSON 代码块。** `group_goal` 工具当场校验并返回结果，管理员能立刻改正。执行中想改计划时，Goal 先暂停，改动等用户确认后才生效。
7. **Goal 增加暂停、终止和「等你」三种状态。** 管理员连续两次推进都没有任何变化，就标成「等你」，不再自动推进。
8. **分四期做：先补测试用的假模型，再做派活协议，然后是刹车，最后是 Goal 升级。** 每期都能单独上线，旧的群和旧的 Goal 可以继续用。

## 1. 现状

代码位置：调度在 `src/octop/infra/bot_groups/turns.py`，数据结构在 `service.py`，表在 `infra/db/migrations/027_bot_groups.sql`。

| 现在的行为 | 代码 | 问题 |
|---|---|---|
| 成员回复正文里 `@` 谁，就叫醒谁 | `RoomTurn.run`，`turns.py:514-519` 用 `mentions(reply)` 算下一批目标 | 顺带提到的名字也会被叫醒。被叫醒的成员只能从最近 40 条群消息里自己找「我要做什么」，没有明确的任务文本 |
| 一条用户消息里，每个成员最多说一次话 | `visited` 集合 | 不会死循环，但「写手写完 → 审稿提意见 → 写手修改」做不了 |
| 管理员派完活后，只在最后写一次「团队汇总」 | `run` 末尾的 `speak(..., wrap=True)` | 管理员不能看完第一批结果再派第二批。多步协作只能开 Goal |
| 并行成员用 `asyncio.gather` 同时跑 | `turns.py:514` | 没有「全部交回再叫醒发起人」的记录。进程重启后，只能靠重新执行整条用户消息、按 slot 跳过已保存的回复来恢复 |
| Goal 由管理员在回复末尾写 ```` ```octop-goal ```` JSON 块保存 | `_goal_edit`、`_GOAL_BLOCK` | 格式不对或改了不允许改的字段时，只能事后提示「目标更新未生效」，模型看不到具体错在哪 |
| Goal 阶段只有标题、负责人、状态和一段证据 | `GoalStage`，`service.py:65` | 没有交付物和可检查的验收项，「说做完了其实没做」只能靠管理员读消息判断 |
| 阶段验收靠管理员在最后一行写 `[ACCEPT 消息ID]` | `_stage_acceptance` | 没有退回修改的路径。管理员不接受时 Goal 停住，用户要手动「继续执行目标」 |
| Goal 只有草稿、执行中、完成三种状态 | `GoalStatus` | 不能暂停或终止，也没有「等你」 |

已经做得好、要保留的：

- 用户 `@` 成员、两种回复方式（管理员先答 / 全员轮流）、`[PASS]` 规则。
- 每个成员在每个群一条独立会话（`ThreadRegistry.CHANNEL_BOT_GROUP`）。
- 进程中断后不重复执行有副作用的回复（`begin_reply` 返回 false 时写「已中断」）。
- Goal 必须由用户确认才执行，完成的阶段必须有证据。

## 2. 参照

两个开源竞品都是 Apache-2.0，都用 TS 写成。我们只借设计，不搬代码。

| 来源 | 借什么 | 不借什么 |
|---|---|---|
| DS Bot `docs/plans/2026-10-07-group-chat.md`、`ds-bot/src/host/coordination-db.js` | 消息分三种：只展示、邀请发言一次、正式派活。正文 `@` 不叫人。派活记进 SQLite，同批并行、全部交回后叫醒发起人一次。派活前查等待图有没有环。按硬信号判断无进展，连续 3 次就暂停 | 整个群状态放在一个 `state.json` 里整份重写；依赖 DSH 的让出回合接口。我们是多用户、可用 PG 的服务端，直接用表 |
| DS Bot `docs/plans/2026-11-01-group-goal.md` | 阶段内多任务并行。通过必须附证据。暂停、终止、「等你」三种状态。连续两次唤醒无进展就转「等你」。Goal 账本放进每轮的群消息，不放系统提示，保住前缀缓存 | 「不设轮数上限」。我们按积分计费，要有上限 |
| Pi Bot `packages/protocol-base/src/groups/dynamic-plan.ts`、`skills/contract.ts` | 每步写明交付物和自动验收项；程序校验后返回固定问题代码，让统筹改写（最多 2 次）；审查角色输出 `{verdict, failures}`；不通过退回原作者修改，同一个审查人复验，最多 2 轮 | 20 步任意依赖图（DAG），每步一个 git worktree；用正则从用户原话里判断「要不要先确认」。我们保持「阶段顺序 + 阶段内并行」，Goal 一律由用户确认 |

## 3. 派活协议

### 3.1 三种消息

| 种类 | 谁发 | 叫醒谁 | 例子 |
|---|---|---|---|
| 展示 | 任何 Bot 的回复正文 | 谁也不叫 | 进度、讨论、汇总。正文里的 `@名字` 只渲染成头像链接 |
| 邀请 | 用户发言、Goal 推进 | 按现有规则：点名的成员并行回答；没点名时，管理员先答模式下只邀请管理员，全员轮流模式下依次邀请每个人 | 用户说「@研究员 查一下竞品」 |
| 派活 | Bot 调用 `group_delegate` | 被派的成员；结果交回后叫醒发起人 | 管理员把调研派给研究员 |

邀请给一次发言机会。派活会留下记录，必须有结果才算结清。

### 3.2 派活工具 `group_delegate`

只在群聊回合中出现，挂在 `AgentManager` 的群成员分支（`infra/agents/manager.py` 的 `elif room_workspace is not None` 处）。群 id、本轮 `request_id` 和当前调用编号由调度器写进 `InboundMessage.metadata`，再由 `infra/gateway/process/processor.py` 中写入 `octop_bot_browser` 的那段代码，按同样方式白名单复制进 `configurable`。这些值模型传不进来。

```
group_delegate(member: str, task: str, expect: str = "") -> str
```

- `member`：成员名或 id，必须是本群当前成员，不能是自己。
- `task`：要做的事，写完整，被派的人只看这段加群上下文。最多 4000 字。
- `expect`：希望交回什么，比如「一个 Markdown 表格，列出 5 家竞品的价格」。可选。
- 返回「已派给 X（编号 C3）。结束这一轮回复；结果到齐后你会被叫醒。」或拒绝原因。

谁能派活：

- 管理员随时可以派。
- 普通成员在处理派给自己的活时，可以再派一层（深度最多 2）。
- 被派的人不能反过来派给正在等自己结果的人，见 §3.5。

一个回合里可以调用多次，派给多个人。这些活组成一批，并行执行。

### 3.3 调度：按记录推进，而不是按回复文本

`RoomTurn.run` 改成一个以 `bot_group_calls` 为准的循环：

1. 用户消息按「邀请」规则叫醒第一批成员，和现在一样。
2. 成员回合结束后，调度器读出这个回合新建的派活记录，把被派成员加入待执行队列。
3. 同一个成员在本群同时只处理一件活，其余排队。这是因为每个成员在一个群里只有一条会话。
4. 被派成员的回复作为普通群消息发布，同时写进派活记录的 `result_message_id`，记录状态改为已交回。
5. 一批活全部交回后，调度器叫醒发起人一次，提示里带上这一批每件活的任务和结果。这次叫醒的 slot 是 `collect:<批次号>`。发起人可以再派一批，也可以直接给出结论。
6. 没有未结的派活、也没有排队的成员时，本条用户消息处理结束。管理员最后一次被叫醒时写的回复标为「团队汇总」，和现在的显示一致。

恢复：进程重启后 `recover_room_turns` 照常重新进入 `send_message`，调度器从表里读出未结的派活继续执行。已经开始但没保存结果的回合，沿用现在的规则写「已中断」，不重复执行。对应的派活记录标为失败，发起人被叫醒时能看到。

### 3.4 次数上限

- 用户每发一条消息，成员回合（包括被派、被叫醒汇总）最多 8 次。群设置里可以调成 1–10，存在 `bot_groups.max_hops`。
- 一个群同时未结的派活最多 8 件。
- 到达上限时停止叫醒新成员，群里出现一行事件：「本轮协作已达到 8 次上限」，带「继续」按钮。点「继续」再给一份同样的额度，计数从 0 开始。
- 全员轮流模式下，用户消息触发的那一圈依次发言不计入上限，和现在一样。

这个上限用来兜底积分。正常的两三步协作碰不到它。

### 3.5 等待成环检查

派活建立一条「发起人等被派人」的边。调用 `group_delegate` 时，如果被派人直接或间接正在等发起人，工具拒绝并返回：

> X 正在等你的结果。直接在回复里给出结果，不要再派回给 X。

这个检查是在表里按 `status='open'` 的记录走一遍图，规模不超过群成员数，不需要额外结构。

### 3.6 无进展暂停

每个成员回合结束时，调度器记一个「进展指纹」：

- 群文件夹的文件清单（路径、大小、修改时间）的哈希。
- 当前 Goal JSON 的哈希。
- 这次回复归一化后的哈希：去掉空白、标点和 `@名字`。

一个回合同时满足下面三条，就算「无进展」：文件指纹没变，Goal 指纹没变，回复哈希和同一成员在本条用户消息里的某次回复相同。连续 3 个无进展回合后，暂停这条链：

- 停止叫醒新成员；已经在跑的回合照常做完。
- 群里出现一行「协作没有新进展，已暂停」，带「继续」按钮。
- 用户发新消息或点「继续」，计数清零，继续执行。

只看硬信号，不靠「收到」「谢谢」这类关键词，也不靠模型自己判断。

### 3.7 停止

群顶部的状态胶囊在有成员干活时显示「全部停止」。点了以后：

- 取消本群所有正在跑的成员回合（`AgentManager.cancel_stream`）。
- 所有未结的派活标为已停止。
- 群里留一行「已停止」。

成员在私聊和其他群里的工作不受影响。

### 3.8 提示词改动

改 `src/octop/i18n/{zh,en}.json` 的 `bot_rooms.*`：

- `context`：删掉「需要派工时在回复中 @成员名」。改为：「需要成员协助时调用 group_delegate，写清任务和要交回什么。正文里的 @ 只是提及，不会通知对方。」
- 新增 `delegated`：被派成员的回合开头使用，内容是「{from} 派给你的活：{task}。希望交回：{expect}。完成后直接回复结果。」
- 新增 `collect`：发起人被叫醒汇总时使用，列出这一批的任务和结果消息 id。
- `wrap`：只在管理员最后一次汇总时使用，意思不变。
- 新增事件文案：上限、暂停、停止、继续、派活被拒绝的原因。

派活上下文放在当轮的用户消息里，不放系统提示，以免破坏前缀缓存。

### 3.9 和现有功能的关系

- **IM 绑定的群**：用户在 IM 里 `@` 的规则不变。暂停和上限的事件以文字发到 IM；回复「继续」等同于点按钮，只认账号主人。
- **隐私 Bot**：仍然不能进群，`group_delegate` 也不能派给群外的 Bot。
- **Chief**：在群里时，Chief 和其他成员一样使用 `group_delegate`。Chief 从私聊往群里派活不在本文范围（属于 T5 的 Chief 调度层）。
- **旧消息**：历史里正文的 `@` 不会被重新解析，界面照常渲染成链接。

## 4. 结构化 Goal

### 4.1 数据结构（v2）

Goal 仍然存在 `bot_groups.goal`（JSON 文本），增加 `version: 2`。读到 v1 时在内存里升级：每个 v1 阶段变成一项任务，负责人沿用，验收项为一条 `manual`，原证据保留。

```
Goal {
  version: 2
  title: str                      # ≤200
  criteria: str                   # 总验收方法，≤4000
  constraints: list[str]          # 用户中途的纠偏，每条 ≤300，最多 20 条
  status: draft | active | paused | waiting_user | done | stopped
  rewrites: int                   # 草稿被程序退回改写的次数，≤2
  stages: [Stage]                 # 1–10 个，按顺序推进
}

Stage {
  id: str                         # [A-Za-z0-9_-]{1,40}，同一 Goal 内唯一
  title: str
  status: pending | active | review | passed
  evidence: str                   # 管理员验收说明，passed 时必填
  tasks: [Task]                   # 1–6 项，同时进行
}

Task {
  id: str
  assignee_id: str                # 本群成员
  task: str                       # ≤4000
  deliverables: [Deliverable]     # 0–5 个
  checks: [Check]                 # 1–10 条
  max_fix_rounds: int = 2         # 0–2
  status: pending | working | reported | fixing | blocked | passed
  fix_rounds: int
  failures: list[str]             # 最近一次检查没通过的项，给成员和界面看
  result_message_ids: list[str]
}

Deliverable {
  id: str
  path: str                       # 相对群文件夹下的 goal/<goal 编号>/，不能含 .. 或绝对路径
  kind: md | docx | xlsx | pptx | csv | any
  sections: list[str] | None      # sections 检查用
}

Check {
  id: str
  kind: exists | opens | sections | table_columns | manual | review
  deliverable: str | None         # 除 manual、review 外必填
  columns: list[str] | None       # table_columns 必填
  text: str | None                # manual 必填：管理员要核对什么
  reviewer_id: str | None         # review 必填，不能是负责人自己
}
```

为什么阶段不做成依赖图：现在的界面、用户心智和管理员提示都是「一步一步来」。阶段内并行已经能覆盖「三个人同时写三章」这类场景。依赖图带来的价值，在我们的场景里抵不上它的复杂度。

### 4.2 程序做的检查

都是纯函数，不调模型，在 `src/octop/infra/bot_groups/checks.py` 实现。

| 检查 | 规则 | 适用文件 |
|---|---|---|
| `exists` | 文件存在且非空 | 任意 |
| `opens` | 复用 `infra/bot_tasks/deliverables.py` 的 `inspect_file`：能打开、有实际内容、没有留下模板占位符、文件名有意义 | 任意 |
| `sections` | Markdown 标题或 docx 标题样式里包含列出的每个章节（忽略大小写和空白） | md、docx |
| `table_columns` | 第一张表的表头包含列出的每一列 | md、csv、xlsx |
| `manual` | 不由程序判断，管理员验收阶段时逐条确认 | — |
| `review` | 由指定成员审查，见 §4.5 | — |

文件读取都经过群工作区（`bot_groups/workspace.py`），本机和云端存储走同一条路径。

### 4.3 草稿校验和问题代码

管理员调用 `group_goal(action="propose", goal=…)` 时，程序先按 Pydantic 校验字段，再做下面的结构检查。有问题就整体拒绝，把问题代码和位置返回给管理员；改写超过 2 次仍不通过，就把问题列给用户。

| 代码 | 含义 |
|---|---|
| `assignee_not_member` | 负责人或审查人不在群里 |
| `reviewer_is_assignee` | 审查人和负责人是同一个成员 |
| `duplicate_id` | 阶段、任务、交付物或检查的 id 重复 |
| `deliverable_path_invalid` | 路径越出 Goal 文件夹，或含有非法字符 |
| `deliverable_path_collision` | 两个交付物的路径相同（按 NFKC 规范化、忽略大小写比较） |
| `automatic_check_required` | 某个交付物没有任何一条程序检查（`exists`、`opens`、`sections`、`table_columns`） |
| `check_target_missing` | 检查指向不存在的交付物 |
| `check_kind_mismatch` | 检查不适用于这种文件，比如对 pptx 做 `table_columns` |
| `sections_missing` | `sections` 检查对应的交付物没有列章节 |
| `too_large` | 阶段、任务或检查的数量超过上限，或 JSON 超过 32 KB |

### 4.4 管理员的工具 `group_goal`

只给群管理员，只在群聊回合出现。它取代回复末尾的 ```` ```octop-goal ```` 代码块。

| action | 何时可用 | 做什么 |
|---|---|---|
| `show` | 任何时候 | 返回当前 Goal 和每项任务的检查结果 |
| `propose` | 没有 Goal，或 Goal 是草稿 | 保存草稿，走 §4.3 的校验。界面出现确认卡 |
| `revise` | 执行中或已暂停 | 改未通过的阶段，必须写原因。Goal 转为暂停，改动作为待确认版本，用户确认后生效。已通过的阶段不能改 |
| `accept_stage` | 当前阶段处于验收中 | 必须写验收说明。只要还有自动检查没通过、审查没通过，或 `manual` 项没逐条回应，就拒绝 |
| `rework` | 当前阶段 | 把某项任务退回负责人，写明缺什么。不占用自动修改的轮数 |
| `complete` | 最后一个阶段已通过 | 对照总验收方法写结论和证据，Goal 转为完成 |
| `wait_user` | 执行中 | 需要用户拍板时用，Goal 转为「等你」 |

普通成员只看得到 `show`，不能改。

### 4.5 执行流程

用户点「开始」后：

1. 第一个阶段转为进行中。调度器为每项任务建一条派活记录（`kind='goal_task'`），并行执行。这和 §3 用的是同一套表和队列，也受同一个次数上限约束，但上限按阶段计算，每个阶段 `任务数 × (1 + max_fix_rounds) + 审查次数 + 4`。
2. 成员收到的提示包括：任务、交付物路径和格式、每条检查、上次没通过的项。要求把文件写到指定路径，回复里说明做了什么。
3. 成员交回后，程序跑这项任务的自动检查：
   - 全部通过：任务进入下一步（审查或等待阶段验收）。
   - 有没通过的，且 `fix_rounds < max_fix_rounds`：自动建一条修改派活给原成员，附上失败项，`fix_rounds` 加 1。不叫醒管理员。
   - 修改轮数用完仍不通过：任务标为 `blocked`，叫醒管理员。管理员可以 `rework`（改派或改要求）、`revise`，或 `wait_user`。
4. 有 `review` 检查的任务，自动检查通过后派给审查人。审查人只看得到工具 `group_review(task_id, verdict, failures)`，`verdict` 只能是 `pass` 或 `fail`，`fail` 时 `failures` 必填（1–10 条，每条 ≤200 字）。不通过时退回原成员修改，占一轮修改次数，改完再交给同一个审查人。
5. 阶段内所有任务都通过后，阶段转为验收中，叫醒管理员。管理员 `accept_stage` 后，调度器自动开始下一阶段。
6. 最后一个阶段通过后，叫醒管理员做总验收，调用 `complete`。

自动推进的刹车：

- 管理员被叫醒后，如果 Goal 没有任何变化，也没有新的派活，记一次「空转」。连续两次空转，Goal 转为「等你」，不再自动叫醒。
- 用户在群里说话、点「继续」，或 Goal 有变化，就清掉「等你」，恢复推进。
- 暂停时不推进；已经在跑的回合做完，结果保存，但不触发下一步。
- 终止时等于 §3.7 的「全部停止」，并把 Goal 标为已终止。

### 4.6 用户确认

- Goal 一律由用户点「开始」才执行，这一点不变。Pi Bot 的「超过 4 步才需要确认」不采用，因为我们的 Goal 本来就是用户主动开的大事。
- 确认卡显示：阶段和任务、每个人负责什么、交付哪些文件、怎么验收，以及「最多约 N 次模型调用」。N 由程序按 §4.5 第 1 步的上限公式算出，不让模型估价。
- 执行中修改计划（`revise`）同样要用户确认。

### 4.7 界面

在 `dashboard/src/pages/OctopBot/GroupRoom.tsx` 现有的 Goal 条上扩展：

- **Goal 条**：标题、当前阶段 / 总数、进度条，加一个状态词（进行中、验收中、已暂停、等你、已完成、已终止）。
- **展开面板**：
  - 顶部一行阶段圆点。点某个阶段，只显示这个阶段的任务。
  - 每项任务一行：负责人头像、任务、交付物链接（打开群文件）、每条检查的通过 / 未通过、修改轮数。
  - 底部按钮：进行中是「暂停」「终止」；暂停或等你时是「继续」；草稿是「开始」「编辑」。
- **群时间线里的事件行**：派出、交回、自动检查未通过并退回、审查结论、阶段通过、暂停、继续、终止。
- **被派成员的回复**：顶部显示一行「回应 @管理员 的派活：{任务摘要}」。

手机端（`mobile/`）在第一期只需显示新的事件行和「继续」按钮，Goal 面板后续再跟进。

## 5. 数据和接口

### 5.1 表

029 已随 `octop-bot-v1.0.7` 发布，所以新开 `030_bot_group_calls.sql` 和 `030_bot_group_calls.pg.sql`，并把 `tests/unit/db/test_db_pool.py` 里的版本断言改为 30。

```sql
CREATE TABLE IF NOT EXISTS bot_group_calls (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  call_id TEXT NOT NULL UNIQUE,
  group_id TEXT NOT NULL REFERENCES bot_groups(group_id) ON DELETE CASCADE,
  request_id TEXT NOT NULL,
  batch_id TEXT NOT NULL,          -- 同一回合派出的一批
  kind TEXT NOT NULL,              -- delegate | goal_task | goal_fix | goal_review
  from_agent TEXT,                 -- 程序派出的 Goal 任务为空
  to_agent TEXT NOT NULL,
  parent_call_id TEXT,             -- 深度检查用
  task TEXT NOT NULL,
  expect TEXT NOT NULL DEFAULT '',
  goal_task_id TEXT,
  status TEXT NOT NULL,            -- queued | running | done | failed | stopped
  result_message_id TEXT,
  created_at INTEGER NOT NULL,
  settled_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_bot_group_calls_open ON bot_group_calls(group_id, request_id, status);

ALTER TABLE bot_groups ADD COLUMN max_hops INTEGER NOT NULL DEFAULT 8;
ALTER TABLE bot_group_turns ADD COLUMN hops INTEGER NOT NULL DEFAULT 0;
ALTER TABLE bot_group_turns ADD COLUMN paused TEXT;  -- NULL | limit | no_progress | stopped
```

- 结清（`done`、`failed`、`stopped`）只能发生一次，在 repo 里用 `UPDATE … WHERE status IN ('queued','running')` 保证，按影响行数判断。
- `bot_group_messages` 增加可空列 `call_id`，用来在界面上把回复和派活关联起来。
- 进展指纹只在内存里比较，不存表。重启后计数归零，代价最多多跑 3 个回合。

### 5.2 HTTP 接口

都在 `src/octop/api/routers/bot_groups.py`，沿用现有的 Owner 鉴权和群归属检查。

| 接口 | 作用 |
|---|---|
| `POST /{group_id}/continue` | 继续被上限或无进展暂停的链，或继续「等你」的 Goal |
| `POST /{group_id}/stop` | 全部停止 |
| `GET /{group_id}/calls?request_id=` | 派活记录，给界面画状态 |
| `POST /{group_id}/goal/pause`、`/goal/resume`、`/goal/stop` | Goal 控制 |
| `PUT /{group_id}/goal` | 保留：用户编辑草稿、确认开始、确认修改。请求体接受 v2；v1 继续兼容一个版本 |
| `PATCH /{group_id}` | `GroupPatch` 增加 `max_hops`（1–10） |

每个新接口都写 `summary`、`response_model`，并补鉴权测试：别人的群返回 404，非 Owner 返回 403。

### 5.3 代码放哪

| 内容 | 位置 |
|---|---|
| 派活记录、调度循环、上限、成环检查、无进展判断 | `src/octop/infra/bot_groups/calls.py`（新），`turns.py` 的 `run`、`run_goal` 改为调用它 |
| Goal v2 模型、v1 升级、草稿校验 | `src/octop/infra/bot_groups/service.py`，校验较长时拆到 `goal.py` |
| 自动检查 | `src/octop/infra/bot_groups/checks.py`（新），复用 `bot_tasks/deliverables.py` |
| `group_delegate`、`group_goal`、`group_review` 工具 | `src/octop/infra/bot_groups/tools.py`（新），在 `manager.py` 群成员分支挂载 |
| repo | `src/octop/infra/db/repos/bot_groups.py`；如果文件太长，派活部分拆到 `bot_group_calls.py` |
| 文案 | `src/octop/i18n/{zh,en}.json` 的 `bot_rooms.*` |
| 界面 | `dashboard/src/pages/OctopBot/GroupRoom.tsx`、`GroupForms.tsx`，新增 `GroupGoalPanel.tsx` |

全部属于本仓库的 Bot 层，不需要改 octop-harness 或 octop-gateway。

## 6. 测试

### 6.1 单元测试（确定性，随 `make all` 跑）

- **调度循环**：用假的 `speak`，覆盖派活、同批并行、全部交回后只叫醒一次、同一成员排队、深度 2 限制、上限暂停、继续后计数归零。
- **成环检查**：直接环、传递环，以及结清后可以再派。
- **无进展判断**：文件变化、Goal 变化、回复归一化后相同 / 不同。
- **重启恢复**：在每个状态之间模拟中断，确认不重复执行、记录能结清。
- **Goal v2**：§4.3 的每个问题代码各一个用例；v1 升级；`accept_stage` 在检查未通过时被拒绝；`revise` 转为暂停并等待确认。
- **自动检查**：md、docx、xlsx、csv 样例文件，包括空表、只有表头、缺章节、模板占位符。
- **正文 `@` 不再派活**：回复里写 `@写手`，确认写手没有被叫醒。
- **跨平台**：路径一律用 `tmp_path` 和 `Path`，遵守 AGENTS.md §7。

### 6.2 集成测试：脚本化假模型

这是第 0 期要先补的基础设施：一个按 agent id 返回预设回复和工具调用的假聊天模型。放在 `tests/support/fake_llm.py`，在 `tests/integration` 里通过 provider 配置接入真实的 `OctopServer`。

| 场景 | 断言 |
|---|---|
| 管理员派两人调研，汇总后再派写手 | 两人并行；管理员恰好被叫醒两次；最终汇总标为「团队汇总」 |
| 写手 ↔ 审稿来回 | 第 3 次无进展后暂停；点「继续」后恢复 |
| 试图派回正在等自己的人 | 工具返回拒绝原因，没有新记录 |
| Goal：两阶段、三项任务，其中一项第一次交回缺列 | 自动退回一次；不叫醒管理员；第二次通过；管理员验收；进入下一阶段 |
| Goal：审查人第一次判不通过 | 退回原成员，同一个审查人复验 |
| Goal 执行中进程重启 | 继续执行，不重复派活 |

### 6.3 真实模型评测（标记 `live`，发版前跑）

沿用任务执行设计 §11.4 的「群聊 Goal：三个 Bot 分工完成一份方案」，增加两项统计：每个 Goal 的模型调用次数，以及自动检查第一次就通过的比例。上线前后各跑一次，比较积分消耗。

## 7. 分期

| 期 | 内容 | 工作量 | 上线后的效果 |
|---|---|---|---|
| G0（已完成） | 脚本化假模型 `tests/support/fake_llm.py`；群聊集成测试骨架 `tests/integration/test_bot_group_scripted.py`，覆盖点名并行、正文 `@` 交接加汇总、成员调用工具写群文件、现有 Goal 的起草到验收 | S–M | 后面每期的多 Bot 流程都能稳定测试 |
| G1（已完成） | `bot_group_calls` 表；`group_delegate` 工具；按记录调度；同批全部交回后叫醒发起人；次数上限；「全部停止」；正文 `@` 不再派活；界面显示「回应派活」和上限事件 | M | 管理员可以多步协作；顺带的 `@` 不再白花积分 |

G1 实现时的取舍：

- 次数上限只计派活引起的成员回合（被派的人干活、发起人被叫醒读结果）。用户消息直接邀请的回合不计，和全员轮流的处理一致。
- Goal 阶段回合里暂不能用 `group_delegate`，工具会提示成员自己完成。阶段内的协作放到 G3 和任务结构一起做。
- 派活深度对所有人统一：从用户或程序发起的回合往下最多两层。管理员读结果的回合沿用它派活时的层级。
- 云端迁入迁出暂不带 `max_hops`，迁过去的群使用默认值 8。
- 手机端暂时把事件行显示成一条普通消息，「继续」按钮先在网页和桌面端提供，IM 里回复「继续」也可以。
| G2（已完成） | 成环检查；无进展暂停；「继续」按钮；IM 里的「继续」 | S | 来回扯皮会自动停下 |

G2 实现时的取舍：无进展按调度的「轮」计算，一轮是同时开工的一批成员回合。一轮里群文件和 Goal 都没变、每位成员说的话归一化后都在本条消息里说过，就算一轮无进展，连续 3 轮暂停。计数只在当前进程里，重启后从 0 开始。
| G3（已完成） | Goal v2 结构；`group_goal` 工具和问题代码；自动检查；自动退回修改；确认卡显示调用上限；Goal 面板 | M | Goal 的交付物能被程序验收 |
| G4（已完成，手机端面板除外） | `review` 检查和 `group_review`；暂停、终止、「等你」；执行中修改需确认；手机端 Goal 面板 | S–M | 质量闭环完整，用户能随时刹车 |

G4 实现时的取舍：

- 管理员用 `group_goal(action=revise)` 提出修改，只能替换还没通过的阶段，并且必须写原因。提交后 Goal 立即暂停，等用户在 `POST /goal/revision` 同意或不同意。同意就应用修改并继续执行；不同意则保持原计划，Goal 仍处于暂停。有待确认的修改时，用户不能直接点「继续」。
- 手机端 Goal 面板没有做。原生 App 要在设备上开发和测试，留给移动端岗位；目前安卓端在群资料里显示「标题 · 状态」。

G3 实现时的取舍：

- 和引擎一起提前做了 G4 的 `review` 检查与 `group_review`、暂停 / 继续 / 终止按钮，以及「等你」状态。G4 只剩执行中修改计划需要用户确认，以及手机端 Goal 面板。
- 次数上限在 Goal 执行时改用计划自身的成员回合预算（`member_turn_budget`），不再用群的 `max_hops`。管理员的验收回合不计入。
- 用户在网页上保存草稿或开始执行时，也会走同一套计划校验。旧的 v1 Goal 在读取时升级为「每阶段一项任务、人工核对」，所以旧数据和旧客户端仍然可用。
- 云端迁移已按 v2 结构映射负责人和审查人。如果桌面端先升级、云端还是旧版本，带 Goal 的群会迁移失败，所以发版时要先部署云端。
- 手机端安卓版只读 Goal 的标题和状态，新增状态会直接显示原词，不影响解析。

G1 和 G3 都依赖 G0。G2 依赖 G1。G3 可以和 G2 并行，但要在 G1 之后，因为 Goal 任务也走派活表。

每期合并前跑 `make all`；改了 `dashboard/` 时加跑 `cd dashboard && npx tsc -b`；改了 i18n 时加跑 `uv run pytest tests/unit/i18n -q`。G1、G3 涉及新增公开接口，合并前请安全岗审查。

## 8. 不做什么

- 不做「一直讨论到没人说话为止」的群聊。
- 不让多个成员同时发言、事后再检查冲突。
- 不做阶段之间的依赖图，也不为并行任务开 git worktree。
- 不让模型估算积分并据此决定要不要确认。
- 不用正则从用户原话里判断意图。
- 不在本文里做 Chief 从私聊跨群派活、跨群总任务面板。这些留给 T5 的 Chief 调度层。

## 9. 已定事项

2026-12-02 拍板，六项均按建议执行。

| # | 问题 | 决定 |
|---|---|---|
| Q1 | 普通成员能不能派活？ | 能，但只能再派一层（深度 2）。只允许管理员派会让「写手请研究员补一个数据」绕一大圈 |
| Q2 | 每条用户消息的协作上限默认多少，要不要让用户在群设置里改？ | 默认 8，群设置可调 1–10 |
| Q3 | 执行中的 Goal，管理员改计划要不要用户重新确认？ | 要。改动可能增加积分消耗，也可能偏离用户确认过的方向 |
| Q4 | 审查（`review`）默认开不开？ | 不默认开，由管理员按任务决定；确认卡上显示哪些任务有审查、会多几次调用 |
| Q5 | 旧的 ```` ```octop-goal ```` 代码块要不要再兼容一段时间？ | G3 上线时就停止解析。旧 Goal 数据在读取时升级，不受影响 |
| Q6 | G0 的假模型要不要顺便覆盖私聊任务和定时任务？ | 先只做群聊需要的部分，接口留成通用的 |

## 7. 协作群：好友和 Bot 在同一个群（F3）

2026-12-03 起，在 Octop Bot 里建的群可以拉进灵策好友。人归灵策（好友关系、好友私聊），Bot 归 Octop；凡是有人和 Bot 一起的群都存在 Octop，灵策 App 里看不到。

### 7.1 成员

- 表 `bot_group_people`（迁移 034）：以灵策账号 id 记人（就是好友接口里的 `userId`，也是云端租户的 `lynxce` SSO subject）。用过 Octop Bot 的人同时记 Octop 用户 id，状态 `active`；没用过的记为 `pending`，第一次打开 Octop Bot 时自动变成 `active`（`claim_invites`）。
- 群主 = `bot_groups.user_id`。能读、能发言的只有群主和 `active` 的人；`bot_group_repo.get(group_id, user_id)` 就按这个判断，其他人一律 404。
- 只有群主能改设置、删群、改群记忆、设 Goal、绑 IM（`owned_row`，成员拿到 403 `BOT_GROUP_OWNER_ONLY`）。
- 拉人：只能拉自己的灵策好友（服务端向灵策取好友列表核对），群主可以关掉“成员可邀请”。没用过 Octop Bot 的好友会以邀请人身份收到一条固定模板的灵策私信。
- 带 Bot：每人只能带自己的 Bot（非群主每人最多 5 个）。人退群或被移出时，他带来的 Bot 一起离开。Bot 只能被它的主人或群主移出。
- 群文件始终放在群主名下（`room_root` 按群主算），所有成员看到的是同一份。

### 7.2 谁 @ 谁付，别人的 Bot 走访客模式

- 有人以后不能再用“所有 Bot 都回”；默认 `mention_only`：没有 @ Bot 的消息只是人之间聊天，不跑任何 Bot。
- 一次 @ 引起的整条链（包括派活）都以发消息的人为触发人：Bot 的会话线程按“Bot + 触发人 + 群”区分，计费用触发人的灵策账号（`_account_for_bot_turn`）。触发人没有灵策账号时直接拒绝，绝不落到 Bot 主人头上。
- 访客回合（触发人不是 Bot 主人）：只在云端运行；不挂主人的连接器（MCP）、云电脑、浏览器、定时任务、知识库、插件、生图生视频和 ACP；`RoomGuestGuard` 只放行群文件读写、网页搜索和群内派活工具；不读主人的团队记忆；不能再叫主人的其他 Bot。
- 所有群回合的文件工具都不能读写群工作区下的 `.octop/`（各成员 Bot 的检查点和 env 文件，含点号开头的文件），这条规则排在最前面；群工作区根目录的 `AGENTS.md`、`MEMORY.md` 等不会被任何 Bot 当作自己的记忆或指令加载。
- 被群主移出的人只有群主能再拉回来。
- Bot 主人可以关掉“允许别人在群里 @”（`PUT /groups/bots/{id}/guests`），默认开。

### 7.3 其他

- 每人每群每分钟最多 20 条消息；消息带发言人（`sender_id` 为灵策 id、`from_me`），被我在灵策拉黑的人的消息对我隐藏。
- @ 人只计入对方的 `mention_count`，不跑 Bot。
- 举报：`POST /groups/{id}/messages/{mid}/report`，转成灵策举报，附消息摘要。
- 有好友的群暂不支持 Goal、转让群主、撤回、SSE 实时事件和推送（推送走 `feature/mobile-push` 的通道）；客户端继续轮询。
