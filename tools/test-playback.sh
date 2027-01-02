#!/usr/bin/env bash
# Run the same playback regression selection on TV and mobile.
set -euo pipefail
cd "$(dirname "$0")/.."
profile=${1:-smoke}
if (( $# )); then shift; fi

case "$profile" in
  smoke)
    tests=(
      SubscriptionScenarioTest.singleSubscriptionLoadsVodAndLiveFromSameDocument
      SubscriptionScenarioTest.failedHomeCachedSiblingAndOnlineSiblingKeepOrderAndJarOwnership
      ScopedPersistenceTest.resumeAcrossConfigsThenReopenKeepsTheNewRouteAndProgress
      SiteSearchSessionTest.oneBrokenSourceDoesNotDiscardOtherSourcesOrLeaveSearchSpinning
      VodFailoverTest.identicalSiteAndVideoIdsAcrossSubscriptionsRemainIndependentOnFailover
      VodFailoverTest.adjacentSeasonCodeAggregatesAcrossSitesWithoutMixingRemakes
      VodFailoverTest.frozenPlaybackPromotesSearchSkipsFailedBackupAndResumesOnce
      VodFailoverTest.manualSwitchResolutionTimeoutAdvancesWithoutRetryingTheSelectedRoute
      VodMarkerScenarioTest.coldOpenThenRecapAndIntroUseOneSeek
      VodMarkerScenarioTest.creditsAndPreviewSaveCompletionBeforeNextEpisode
      VodMarkerScenarioTest.undoSurvivesSourceChangeButReplayRestoresSkipping
      VodMarkerScenarioTest.deliberateSeekIntoCreditsAllowsWatchingUntilReenabled
      ChapterDetectorTest.protectsNamedPostCreditsScenesBeforePreview
      LiveParserTest.readsUrlTvgFallbackAndTrimsStreamUrl
      LiveContinuityTest.alternatingStatesWithFrozenFramesAdvanceToDistinctLine
      ExoPlaybackHistoryTest.firstFrameResumePersistsMovingProgressAcrossReopen
      ExoPlaybackHistoryTest.explicitSeekToZeroReplacesProtectedResumePoint
      ExoPlaybackHistoryTest.failedHandoffKeepsPreviousPlayableRouteAndPosition
      ExoPlaybackHistoryTest.confirmedHandoffCommitsRouteAndProgressTogether
      ExoPlaybackHistoryTest.engineReplacementIgnoresLateCallbacksEvenWithReusedSessionId
      ExoPlayerEngineSeekTest.firstFrameBeforeReadyCorrectsResumeAndTracksProgress
      ExoPlayerEngineSeekTest.correctiveSeekFailureKeepsTargetForFallback
      MyOkhttpDataSourceTest.paddedHeadersCannotOverrideSeekRangeOrDuplicateCredentials
      MediaPrefixTest.fragmentedProxyPlaylistWithBlankLinesBeatsBinaryHeader
      MediaPrefixTest.htmlWithMultilineDoctypeIsRejectedEarly
      DanmakuControllerTest.hiddenSeekDuringBufferingResumesAtTheNewSpeedWithoutRestarting
      DanmakuLoadGateTest.switchAndRetryWithSharedProxyRejectsOldSuccessAndFailure
      SettingReadFallbackTest.volumeAndLoudnessChangesStayIndependentAndNotifyActivePlayer
      DynamicVolumeAudioProcessorTest.zeroLoudnessMutesPcmEvenWhileSystemVolumeIsZero
      MpvAudioTest.loudnessUsesBothSystemAndPlayerVolume
    )
    ;;
  daily)
    tests=(
      SubscriptionScenarioTest ConfigSourceSelectionTest VodConfigMergeTest LiveConfigRefreshTest
      ScopedPersistenceTest HistoryPosterTest VodHistoryProductTest SiteSearchSessionTest
      SearchSorterTest VodPlaybackProductTest VodSmartPlaybackTest VodFailoverTest
      VodMarkerScenarioTest VodPlaybackFlowTest ChapterDetectorTest PlaybackMarkersTest EpisodeNavigatorTest
      PlaybackContinuityTest HistoryWriteFailureTest PlaybackRecoveryTest
      LiveParserTest LiveChannelNavigatorTest LiveRecoveryTest LiveContinuityTest LiveStallMonitorTest
    )
    ;;
  core)
    tests=(
      SubscriptionScenarioTest '*Config*Test' '*History*Test' ScopedPersistenceTest
      '*Search*Test' '*Vod*Test' '*Live*Test' '*Playback*Test' '*Recovery*Test'
      ChapterDetectorTest EpisodeNavigatorTest EpisodeMatcherTest SourceHealthRegistryTest SpiderRepositoryTest
    )
    ;;
  android)
    tests=(RoomHistoryIntegrationTest ExoNetworkIntegrationTest ExoRoomIntegrationTest AudioLevelIntegrationTest VodApiIntegrationTest)
    ;;
  integration)
    tests=(
      ExoStandbyTest StandbyLoadControlTest VodPreloadPolicyTest VodMediaProbeTest LiveRecoveryTest PlaybackHttpIntegrationTest PlaybackMetricsTest VodBackupResolverTest VodPlaybackResolverTest ParseJobTest
      SubscriptionScenarioTest ScopedPersistenceTest ExoPlaybackHistoryTest PlaybackContinuityTest
      VodFailoverTest VodMarkerScenarioTest VodPlaybackFlowTest VodPlaybackProductTest
      PlaybackSourcePipelineTest PlaybackTracksTest IjkInitialSeekTest MpvPropertiesTest
      SiteSearchSessionTest LiveContinuityTest DanmakuControllerTest
    )
    ;;
  failure)
    tests=(
      ExoStandbyTest StandbyLoadControlTest VodMediaProbeTest LiveRecoveryTest EngineCleanupTest VodPlaybackCoordinatorTest VodConfigParseSelectionTest PlaybackHttpIntegrationTest VodBackupResolverTest VodPlaybackResolverTest ParseJobTest HistoryWriteFailureTest ExoPlaybackHistoryTest ExoPlayerEngineSeekTest PlaybackRecoveryTest
      PlaybackContinuityTest VodFailoverTest VodRecoveryFlowTest LiveStallMonitorTest LiveContinuityTest
      MyOkhttpDataSourceTest MediaPrefixTest PlaybackSourcePipelineTest MpvHttpBridgeTest
    )
    ;;
  scale) tests=(ConfigScaleTest HistoryScaleTest PlaybackScaleTest SearchScaleTest) ;;
  stress) tests=(PlaybackStressTest) ;;
  random) tests=(PlaybackRandomTest) ;;
  *) echo "Usage: $0 [smoke|daily|core|integration|failure|stress|scale|random|android] [Gradle options...]" >&2; exit 2 ;;
esac

if [[ "$profile" == daily || "$profile" == core ]]; then
  tests+=('com.fongmi.android.tv.player.exo.*' ExoPlayerEngineSeekTest ExoPlaybackHistoryTest)
  tests+=('*Danmaku*Test' 'Danmu*Test' '*Volume*Test' MpvAudioTest SettingReadFallbackTest)
fi

args=()
if [[ "$profile" == android ]]; then args+=(-PplaybackAndroidTests); fi
if [[ "$profile" == core ]]; then args+=(:core:test); fi
for target in Leanback Mobile; do
  args+=(":app:test${target}JavaArm64_v8aDebugUnitTest")
  for test in "${tests[@]}"; do args+=(--tests "$test"); done
done
exec bash ./gradlew --continue "${args[@]}" "$@"
