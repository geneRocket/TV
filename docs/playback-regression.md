# 播放场景回归

在仓库根目录使用 Bash 运行。三个档位都检查电视端和手机端的 Java ARM64 Debug 变体。省略档位默认执行冒烟测试。脚本会把档位后的参数传给 Gradle。

| 命令 | 适用时机 | 范围 |
| --- | --- | --- |
| `bash tools/test-playback.sh smoke` | 提交前快速检查 | 10 条关键路径，包含配置、历史、搜索、聚合、点播恢复和直播 |
| `bash tools/test-playback.sh daily` | 日常开发 | 执行相关测试类，增加缓存开关、配置刷新、选台、历史读写、失败和取消 |
| `bash tools/test-playback.sh core` | 修改共享逻辑后 | 扩展到配置、历史、搜索、播放、解析、恢复相关测试类和整个 core 模块 |

## 关键验收场景

| 场景 | 预期 | 测试类 |
| --- | --- | --- |
| 单接口同时提供点播和直播 | 两种加载器都能读取有效数据 | SubscriptionScenarioTest |
| 首页接口离线、另一路使用缓存、第三路在线 | 去重后保留有效来源顺序，同名站点按接口区分，点播和直播各自使用所属 JAR | SubscriptionScenarioTest |
| 跨接口同集续播、保存再重读 | 使用新线路地址和最新进度，单独查询原接口仍能读到原记录 | ScopedPersistenceTest |
| 删除聚合历史时有异步写入 | 队列排空后已删记录不再出现，作用域外记录不受影响 | ScopedPersistenceTest |
| 多站点搜索部分失败、同词重搜 | 其他结果仍可用，旧任务不能覆盖新结果 | SiteSearchSessionTest |
| 两接口使用相同站点键和影片 ID | 搜索保留两路，聚合显示一项，换源沿用原进度 | VodFailoverTest |
| 点播卡死、第一备用源失效、手动换源后失败 | 尝试下一可用来源，忽略旧回调，遵守自动换源设置 | VodFailoverTest |
| 直播画面冻结、缓冲与就绪交替 | 继续检查实际进度，超时后跳过重复地址，旧计时器不再触发 | LiveContinuityTest |
| 直播短时缓冲、后台停留、切台 | 有实际播放进度时保留线路，后台时间不计入卡顿 | LiveContinuityTest |

测试使用模拟接口、内存存储、播放器事件和可控时钟。设备端还需验收真实解码、弱网、画面切换和遥控器交互，已有工具见 [Android UI 冒烟测试](../tools/android-ui-smoke/README.md)。

Gradle 会在 `app/build/reports/tests/` 及 `core/build/reports/tests/` 写入对应任务的报告。后续运行相同任务会覆盖上次报告。三档测试存在重叠，统计用例时应分开计数。
