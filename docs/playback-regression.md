# 播放场景回归

在仓库根目录使用 Bash 运行。九个档位都检查电视端和手机端的 Java ARM64 Debug 变体。省略档位默认执行冒烟测试。脚本会把档位后的参数传给 Gradle。

| 命令 | 适用时机 | 范围 |
| --- | --- | --- |
| `bash tools/test-playback.sh smoke` | 提交前快速检查 | 30 条关键路径，包含配置、历史、搜索、聚合、点播恢复、Exo 续播、请求头、引擎重建与进度存储、片头片尾与彩蛋、直播、弹幕、音量和响度 |
| `bash tools/test-playback.sh daily` | 日常开发 | 执行相关测试类，增加 Exo 历史写入与重读、格式识别和回调顺序、章节识别、选集、循环播放、缓存开关、配置刷新、选台、历史读写、失败和取消，以及弹幕解析、音量设置和响度限制 |
| `bash tools/test-playback.sh core` | 修改共享逻辑后 | 扩展到 Exo、章节、选集、配置、历史、搜索、播放、解析、恢复、弹幕和音频相关测试类和整个 core 模块 |
| `bash tools/test-playback.sh integration` | 跨模块变更 | 接口、搜索、聚合、播放会话、切换引擎、换源、历史写入与重读 |
| `bash tools/test-playback.sh failure` | 排查异常和重试 | 写入失败、网络中断、分片错误、卡顿、过期回调和恢复策略 |
| `bash tools/test-playback.sh scale` | 大数据量与并发 | 50 个接口合并 5,000 个站点、10 万条内存历史复用索引、1,000 个站点并发调度、10 万步随机播放操作 |
| `bash tools/test-playback.sh stress` | 高频操作和长时间采样 | 各 1,000 次切集、换源和引擎创建释放，模拟 24 小时进度采样 |
| `bash tools/test-playback.sh random` | 排查操作顺序问题 | 4 组固定种子，每组 500 步，组合拖动、切集、换源、暂停、缓冲、失败、前后台与退出重进 |
| `bash tools/test-playback.sh android` | 修改点播接口、数据库、迁移或 Exo 网络层 | Robolectric API 28 下的搜索与换源、Room 文件、事务与升级、Exo 回环请求和播放进度落盘 |

首次运行 android 档需要从 Maven 下载 Robolectric 和 Android 运行库。常规 JVM 测试无需这组依赖。CI 在 dev、main 的推送和拉取请求中单独运行 android 档，归档 XML 后再执行两端 JVM 全量测试。

## Android 集成测试怎么运行

在仓库根目录运行 `bash tools/test-playback.sh android`。脚本通过 `-PplaybackAndroidTests` 加载 `app/src/playbackAndroidTest` 和导出的 Room 表结构，在电视端和手机端各执行同一批场景。结果保存在 `app/build/test-results/test*DebugUnitTest/`。切换测试档位会覆盖本地报告。

- `VodApiIntegrationTest` 在本机模拟两个 type 4 接口和一个 type 1 直连站点。三个站点使用相同的站点名、原始键和影片 ID，各自要求不同的 Cookie。测试通过项目的搜索、详情、播放、JSON 解析和换源代码请求本地接口，核对请求参数、次数和最终分片内容。测试模拟 Exo 回调并按秒推进采样时间。自动换源用例由实际卡顿检测和恢复策略发起切换，测试代码接替页面执行备用源搜索、预检和播放。
- `RoomHistoryIntegrationTest` 用原生 SQLite 和应用的 Room 构建器创建独立文件。写入后关闭数据库并重新打开，检查迁移、事务、删除和多接口历史。
- `ExoNetworkIntegrationTest` 在 127.0.0.1 的随机端口启动 NanoHTTPD，使用应用的 OkHttp 数据源发送请求，核对响应状态、请求次数和读取到的字节。无需外部视频接口。
- `ExoRoomIntegrationTest` 模拟 Media3 播放器回调，运行应用的 Exo 引擎、播放会话和历史保存逻辑。测试按顺序执行待写入任务，再重开 Room 文件核对线路、集数和位置。

这组测试运行在 JVM 上。硬件解码、画面黑屏、音画同步和遥控器操作仍需在设备上验证。

## 关键验收场景

| 场景 | 预期 | 测试类 |
| --- | --- | --- |
| 点播分页搜索、同名站点、切集、直连与二次 JSON 解析 | 参数与请求头属于当前站点，切集不重复请求详情，直连不调用播放接口 | VodApiIntegrationTest |
| 备用源轻量验证 | 对普通直链识别空响应、错误状态和伪装的 HTML，跳过带查询参数的链接与本地代理，保留拒绝 Range 的站点 | VodMediaProbeTest |
| Exo 换源和连播 | 待播时当前播放继续，失败或取消不切换，接管时使用最新进度，请求头不同则重新准备 | ExoStandbyTest |
| 下一集预加载 | 稳定播放后只尝试一次，缓冲不足不启动。待播缓冲达到 5 秒且可起播后停止继续加载，正式播放后恢复常规策略 | VodPreloadPolicyTest、StandbyLoadControlTest |
| 预加载接口复用 | 下一集复用匹配的播放响应，后台遇到二次解析时退出，不打断当前集 | VodApiIntegrationTest |
| 直播相邻频道 | 同组前后频道各探测最多两条可比较的直链，不重复请求当前地址，不影响当前选线 | LiveRecoveryTest |
| 点播卡住、缓冲、暂停与恢复 | READY 停滞 10 秒、持续缓冲 15 秒触发换源，暂停时间不计入。关闭自动切换且没有替代线路时缓冲 60 秒只报错一次 | VodApiIntegrationTest |
| 备用源再次卡住、解析超时和重复报错 | 已确认续播后使用最新进度，未到达续播点时保留原目标。旧引擎和旧解析回调不消耗下一候选 | VodFailoverTest |
| 取消慢搜索、换源失败、缓存复用、倒序目录和缺集 | 取消后线程可复用，失败时旧源仍可读，预加载结果只消费一次，按集名匹配且不跳错集 | VodApiIntegrationTest |
| 换源成功或失败、暂停回拖、首帧前失败 | 新线路进度推进后才写入，失败时保留可播线路，回拖位置传给下次启动的引擎 | ExoRoomIntegrationTest |
| 多接口同名历史、排队写入后删除、封面迟到、导入冲突 | 聚合保留最新进度，单接口删除不影响其他接口，旧图不会覆盖新图，导入冲突整批回滚 | RoomHistoryIntegrationTest |
| 无后缀播放列表、错误后缀、HTML、503 和请求头变化 | 首读无损复用探测内容，错误响应可释放，重试和独立请求头使用新请求 | ExoNetworkIntegrationTest |
| 分片中途断开、跨端口重定向 | 按实际读取字节续传，跨端口跳转保留接口 Cookie 和拖动范围，目标站点可覆盖 Cookie，Authorization 遵循 OkHttp 默认行为 | ExoNetworkIntegrationTest |
| 快速切集、换引擎、片尾跳过、无痕播放、回拖退出 | 重开数据库后仅保留最后允许提交的集数和进度，已看完的剧集从头播放 | ExoRoomIntegrationTest |
| 416、忽略 Range、同源重定向 | 区分文件末尾与越界，按请求长度停止读取，保留 Cookie 和拖动偏移 | ExoNetworkIntegrationTest |
| 真实 Room 文件关闭重开、事务抛错、29 → 30 → 31 升级 | 异步回拖进度落盘，失败事务回滚，旧历史保留且表结构通过 Room 校验 | RoomHistoryIntegrationTest |
| 本地 HTTP 清单重定向、跨端口跳转、分片 403 | 相对路径按最终地址解析，跨源不带 Cookie 和 Authorization，同源可带 Range 再请求 | PlaybackHttpIntegrationTest |
| Exo 数据源遇到超时、403、404、取消探测 | 保留 Media3 错误分类，取消阻塞请求后下一次请求仍能成功 | ExoNetworkIntegrationTest |
| 备用线路和两个站点同时阻塞、快速切集和连续手动换源 | 手动换源可以独立完成，旧集任务取消，已消费的候选释放位置，迟到的结果不能覆盖新选择 | VodBackupResolverTest |
| 解析线程被占用时取消 500 个任务 | 已取消的任务立即移出队列，不调用站点，关闭后线程池可退出 | VodPlaybackResolverTest |
| 连续网络错误、解析回调抛错 | 同轮恢复不回到已尝试播放器，解析任务释放且不重复通知 | PlaybackRecoveryTest、ParseJobTest |
| 写入被拒绝、数据库异常、失败时收到新进度 | 清理未写入的缓存，下次保存可继续，新进度不被旧任务清掉 | HistoryWriteFailureTest |
| 写入乱序、排队后删除 | 旧进度不覆盖回拖值，删除后不恢复旧记录 | HistoryWriteFailureTest |
| 快速切集、连续换源后回到原站 | 只接受最新请求，忽略迟到的成功、失败和结束事件 | PlaybackStressTest、PlaybackContinuityTest |
| 画面冻结但音频时钟前进 | 可读取视频帧数时识别冻结，后台或纯音频沿用播放时钟 | VodFailoverTest |
| 自动换源期间拖动、切集、退出 | 保留用户最新意图，失效的请求不再驱动播放 | VodFailoverTest |
| 多次断网与恢复 | 同一轮只保留一个检查任务，恢复后重试一次 | VodRecoveryFlowTest |
| HLS 分片返回 403、404 或超时 | 根据 Media3 错误类型限制重试和播放器切换 | PlaybackRecoveryTest |
| 服务器忽略 Range、短读或提前结束 | 200 时丢弃指定前缀，206 不重复跳过，越界报错 | MyOkhttpDataSourceTest |
| Exo → MPV → IJK → Exo | 播放和暂停两种状态下保留进度、倍速和播放意图 | ExoPlaybackHistoryTest |
| 播放中开关无痕、修改标记、重载字幕、切换音轨 | 下次采样应用新设置，重载或选轨不丢失位置 | ExoPlaybackHistoryTest |
| 暂停十分钟、刷新列表、重解析过期地址 | 暂停不触发卡顿，刷新不重播，重新解析后使用新地址和原进度 | PlaybackContinuityTest |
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

## 播放诊断

在网页控制页选择「获取播放诊断」。汇总只在当前进程内存中保留，点击「清空」同时清除统计和错误记录。汇总不保存地址和凭据，原有错误详情可能包含令牌，分享前请去除敏感内容。

- 点播按一次播放请求计算。播放器就绪、续播位置确认后，连续采样看到进度推进才计为成功。有可用的视频帧计数时还要求帧数增加。开始播放前报错计为失败。取消、被替换或结束时尚无结论的请求不计入分母。成功后再卡顿不改写起播结果。
- 换源统计是保留进度且站点或线路变化的点播请求子集，包含手动与自动切换。尚未进入播放协调器的候选源预检不计入。
- 接口耗时从发起播放到进入解析，直连时截至获得可播放结果，包含本地调度。解析耗时从进入解析到返回结果。准备耗时从获得结果到首次就绪。三项只统计到达就绪的请求。
- Exo 首帧从引擎准备到首次渲染回调。OkHttp 响应头耗时按 Exo 自定义数据源每次取得响应头的请求计，包含分片和 HTTP 错误响应。各项样本数独立，不能将网络均值与准备均值相加。

## 复现与验证范围

压力测试使用虚拟时钟，每秒采样一次，24 小时共 86,400 次，检查写入节流、队列长度、定时器和监听器释放。随机测试的种子固定为 7、1949、20261231 和 0x5eed。按照失败信息中的种子、步骤和动作检查对应操作，重跑 random 档可复现相同序列。

三播放器交接使用 Exo 适配层、MPV 属性模型和 IJK 准备回调。切换音轨检查会话传递，分片失败检查 Media3 异常到恢复动作的映射。设备验收时还需播放多音轨视频并切换语言，确认声音和画面连续，使用可控 HLS 服务中断中间分片，再恢复网络检查续播。长时间运行时还需观察设备内存、解码器和音频输出资源释放。

单独运行 Exo 与历史联动测试可使用以下命令。

```bash
bash gradlew :app:testLeanbackJavaArm64_v8aDebugUnitTest --tests ExoPlaybackHistoryTest \
  :app:testMobileJavaArm64_v8aDebugUnitTest --tests ExoPlaybackHistoryTest
```

联动测试从 Media3 回调驱动 ExoPlayerEngine，经过播放会话、点播协调器、历史控制器和 HistoryRepository。测试排空异步写入队列后，用同一个内存 DAO 重建 HistoryStorage 和仓库读回记录，避免只验证缓存。该组使用内存 DAO，android 档另用真实 SQLite 文件验证 Room。两组都未模拟设备强杀进程时尚未完成的写入。

测试使用模拟接口、内存存储、播放器事件和可控时钟。设备端还需验收真实解码、弱网、画面切换、弹幕渲染同步、扬声器响度和遥控器交互，已有工具见 [Android UI 冒烟测试](../tools/android-ui-smoke/README.md)。

Gradle 会在 `app/build/reports/tests/` 及 `core/build/reports/tests/` 写入对应任务的报告。后续运行相同任务会覆盖上次报告。各档测试存在重叠，统计用例时应分开计数。

## 待播和切台的设备验收

- 在非计费网络使用 Exo 连播两集。第一集连续播放 15 秒以上，剩余 3 至 90 秒且缓冲充足时，检查下一集的媒体请求、声音及内存。暂停、切集、拖动到缓冲区外后检查资源释放。
- 同集换源时分别测试正常视频、失效地址、慢响应和当前源仍在前进的情况。对照播放器日志与录屏检查首帧、声音重叠、黑屏间隔及实际接管位置。待播 READY 只能说明播放器已就绪，不能证明已经显示首帧。
- 对低内存、隧道模式、单硬解实例和 DRM 设备验证原有单播放器路径。使用直播多线路连续换台，再进入回看，检查探测请求不进入回看流程。
