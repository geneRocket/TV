# 播放场景回归

在仓库根目录使用 Bash 运行。三个档位都检查电视端和手机端的 Java ARM64 Debug 变体。省略档位默认执行冒烟测试。脚本会把档位后的参数传给 Gradle。

| 命令 | 适用时机 | 范围 |
| --- | --- | --- |
| `bash tools/test-playback.sh smoke` | 提交前快速检查 | 30 条关键路径，包含配置、历史、搜索、聚合、点播恢复、Exo 续播、请求头、引擎重建与进度存储、片头片尾与彩蛋、直播、弹幕、音量和响度 |
| `bash tools/test-playback.sh daily` | 日常开发 | 执行相关测试类，增加 Exo 历史写入与重读、格式识别和回调顺序、章节识别、选集、循环播放、缓存开关、配置刷新、选台、历史读写、失败和取消，以及弹幕解析、音量设置和响度限制 |
| `bash tools/test-playback.sh core` | 修改共享逻辑后 | 扩展到 Exo、章节、选集、配置、历史、搜索、播放、解析、恢复、弹幕和音频相关测试类和整个 core 模块 |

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
| 正片开场后连续播放前情和片头 | 保留开场剧情，进入前情后一次跳至片头结束，缓冲中不跳 | VodMarkerScenarioTest |
| 手动标记与章节冲突、短番外套用长剧标记 | 优先使用有效手动标记，超出半集的标记仅本集回退到章节 | VodMarkerScenarioTest |
| 撤销跳片头后跨站换源、关闭跳片头后重载 | 保留本集选择和实际位置，重播或切集恢复默认规则 | VodMarkerScenarioTest |
| 拖进片尾、连续拖动、从片尾续播 | 尊重主动观看片尾的选择，最后一次拖到片尾前仍可正常自动切集 | VodMarkerScenarioTest、VodPlaybackFlowTest |
| 片尾接预告、倒序播放、单集循环 | 跳片尾前保存看完进度，按播放顺序切集或重播 | VodMarkerScenarioTest、VodPlaybackFlowTest |
| 最后一集重复采样后回拖 | 只触发一次切集，回拖后按实际位置保存 | VodMarkerScenarioTest |
| MPV 章节乱序、错误时间、缺失标题 | 按时间计算边界，忽略错误时间，保留无标题章节的边界 | ChapterDetectorTest |
| 片尾字幕后有彩蛋和预告 | 保留彩蛋，只跳过最后连续的预告章节 | ChapterDetectorTest |
| 直播画面冻结、缓冲与就绪交替 | 继续检查实际进度，超时后跳过重复地址，旧计时器不再触发 | LiveContinuityTest |
| 直播短时缓冲、后台停留、切台 | 有实际播放进度时保留线路，后台时间不计入卡顿 | LiveContinuityTest |
| 隐藏弹幕后切集或在缓冲时拖动 | 重新显示时从当前播放位置和倍速继续，同一集不重复启动 | DanmakuControllerTest |
| 换源后弹幕地址相同、失败后重试 | 旧请求的成功或失败回调不能覆盖本次结果 | DanmakuLoadGateTest |
| 独立调节播放器音量与响度 | 音量限制在 0 到 1，响度单独保存，移除监听后不再通知 | SettingReadFallbackTest |
| Exo 首帧续播、位置卡住、时长变化 | 确认播放进度推进后才提交恢复位置和新时长，重开后从保存点继续 | ExoPlaybackHistoryTest |
| 同一毫秒连续保存或主动回拖到零 | 保留最后一次明确选择，重开后不恢复旧进度 | ExoPlaybackHistoryTest |
| 换源成功、失败、换源后立即拖动 | 新源可用后同时更新线路与进度，失败保留原线路 | ExoPlaybackHistoryTest |
| 更换引擎时新旧会话编号相同 | 忽略旧引擎迟到的就绪与错误，未播放成功的目标不写入历史 | ExoPlaybackHistoryTest |
| 暂停退出、缓冲时退出、挂起、无痕模式 | 保留有效进度和已知时长，无痕播放不覆盖已有记录 | ExoPlaybackHistoryTest |
| 切集、跳片尾、合并异步写入 | 新集就绪后更新集数，跳过片尾保存看完状态，重建仓库后能读到最终快照 | ExoPlaybackHistoryTest |
| Exo 首帧或播放回调先于就绪通知 | 首次播放前校正续播目标，随后按实际播放进度更新 | ExoPlayerEngineSeekTest |
| Exo 纠正进度时缓冲、拖动、报错 | 失败后保留最新目标供换源使用，落点不准时不循环跳转 | ExoPlayerEngineSeekTest |
| Exo 暂停续播、播完回拖、停止后回调 | 暂停时应用起点，回拖可重播，停止或失败后忽略迟到的通知 | ExoPlayerEngineSeekTest |
| 代理分片返回 HLS、DASH 或 HTML 错误页 | 按响应内容识别播放清单，原样回放探测字节，拒绝多行 HTML 文档声明 | MediaPrefixTest |
| 请求头含空格、大小写差异或空值 | 保留有效来源凭据，拖动时只发送当前请求的字节范围 | MyOkhttpDataSourceTest |
| Exo 静音、解除静音和音量突变 | 响度为零时输出静音，恢复后双声道按音量与响度上限处理 | DynamicVolumeAudioProcessorTest |
| MPV 调节系统音量和播放器音量 | 压缩阈值随两种音量变化，输出音量不超过用户设置 | MpvAudioTest |

单独运行 Exo 与历史联动测试可使用以下命令。

```bash
bash gradlew :app:testLeanbackJavaArm64_v8aDebugUnitTest --tests ExoPlaybackHistoryTest \
  :app:testMobileJavaArm64_v8aDebugUnitTest --tests ExoPlaybackHistoryTest
```

联动测试从 Media3 回调驱动 ExoPlayerEngine，经过播放会话、点播协调器、历史控制器和 HistoryRepository。测试排空异步写入队列后，用同一个内存 DAO 重建 HistoryStorage 和仓库读回记录，避免只验证缓存。测试未覆盖真实解码、Room 文件写入或进程被杀时未完成的写入。

测试使用模拟接口、内存存储、播放器事件和可控时钟。设备端还需验收真实解码、弱网、画面切换、弹幕渲染同步、扬声器响度和遥控器交互，已有工具见 [Android UI 冒烟测试](../tools/android-ui-smoke/README.md)。

Gradle 会在 `app/build/reports/tests/` 及 `core/build/reports/tests/` 写入对应任务的报告。后续运行相同任务会覆盖上次报告。三档测试存在重叠，统计用例时应分开计数。
