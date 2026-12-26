package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Tracks;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Subtitle;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.databinding.DialogTrackBinding;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.player.custom.TrackNameProvider;
import com.fongmi.android.tv.ui.adapter.TrackAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import tv.danmaku.ijk.media.player.misc.ITrackInfo;

public final class TrackDialog extends BaseDialog implements TrackAdapter.OnClickListener, SearchSubtitleDialog.Listener {

    private final TrackNameProvider provider;
    private final TrackAdapter adapter;
    private DialogTrackBinding binding;
    private Listener listener;
    private ChooserListener cListener;
    private PlaybackController player;
    private PlayerSession boundSession;
    private long boundSessionId;
    private String name;
    private boolean vod;
    private int type;

    public static TrackDialog create() {
        return new TrackDialog();
    }

    public TrackDialog() {
        this.adapter = new TrackAdapter(this);
        this.provider = new TrackNameProvider();
    }

    public TrackDialog chooser(ChooserListener listener) {
        this.cListener = listener;
        return this;
    }

    public TrackDialog player(PlaybackController player) {
        this.player = player;
        boundSession = player.session();
        boundSessionId = boundSession.state().getSessionId();
        return this;
    }

    private boolean ownsPlayback() { return player != null && player.ownsSession(boundSession, boundSessionId); }

    public TrackDialog name(String name) {
        this.name = name;
        return this;
    }

    public TrackDialog vod(boolean vod) {
        this.vod = vod;
        return this;
    }

    public TrackDialog type(int type) {
        this.type = type;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof BottomSheetDialogFragment) return;
        show(activity.getSupportFragmentManager(), null);
        this.listener = (Listener) activity;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogTrackBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(adapter.addAll(getTrack()));
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.recycler.post(() -> {
            int selected = adapter.getSelected();
            if (selected >= 0 && selected < adapter.getItemCount()) binding.recycler.scrollToPosition(selected);
        });
        binding.recycler.setVisibility(adapter.getItemCount() == 0 ? View.GONE : View.VISIBLE);
        binding.search.setVisibility(type == C.TRACK_TYPE_TEXT && vod ? View.VISIBLE : View.GONE);
        binding.choose.setVisibility(type == C.TRACK_TYPE_TEXT && vod ? View.VISIBLE : View.GONE);
        binding.subtitle.setVisibility(type == C.TRACK_TYPE_TEXT ? View.VISIBLE : View.GONE);
        binding.title.setText(ResUtil.getStringArray(R.array.select_track)[type - 1]);
    }

    @Override
    protected void initEvent() {
        binding.search.setOnClickListener(this::onSearch);
        binding.choose.setOnClickListener(this::showChooser);
        binding.subtitle.setOnClickListener(this::onSubtitle);
    }

    private void onSearch(View view) {
        if (!ownsPlayback()) { dismiss(); return; }
        if (name != null && !name.isEmpty()) {
            SearchSubtitleDialog.create().title(name).listener(this).show(getActivity());
        } else {
            // 如果没有传递名字，则尝试从activity获取视频标题
            String videoTitle = "";
            if (getActivity() != null && getActivity().getIntent() != null) {
                String intentName = getActivity().getIntent().getStringExtra("name");
                if (intentName != null && !intentName.isEmpty()) {
                    videoTitle = intentName;
                } else if (getActivity().getTitle() != null && !getActivity().getTitle().toString().isEmpty()) {
                    videoTitle = getActivity().getTitle().toString();
                }
            }
            SearchSubtitleDialog.create().title(videoTitle).listener(this).show(getActivity());
        }
        dismiss();
    }

    private void onSubtitle(View view) {
        if (!ownsPlayback()) { dismiss(); return; }
        listener.onSubtitleClick();
        dismiss();
    }

    private void showChooser(View view) {
        if (!ownsPlayback()) { dismiss(); return; }
        if (cListener != null) cListener.showChooser(this);
        else FileChooser.from(this).show(new String[]{MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_SSA, MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_TTML, "text/*", "application/octet-stream"});
        player.pause();
    }

    @Override
    public void onSubtitleSelected(Subtitle subtitle) {
        if (!ownsPlayback()) return;
        // 将选择的字幕转换为Sub对象并设置到播放器
        if (player != null) {
            player.setSub(Sub.from(subtitle.getUrl()));
        }
    }

    private List<Track> getTrack() {
        List<Track> items = new ArrayList<>();
        if (player.isExo()) addExoTrack(items);
        if (player.isIjk()) addIjkTrack(items);
        if (player.isMpv()) items.addAll(player.getMpvTracks(type));
        return items;
    }

    private void addExoTrack(List<Track> items) {
        List<Tracks.Group> groups = player.exo().getCurrentTracks().getGroups();
        for (int i = 0; i < groups.size(); i++) {
            Tracks.Group trackGroup = groups.get(i);
            if (trackGroup.getType() != type) continue;
            for (int j = 0; j < trackGroup.length; j++) {
                Track item = new Track(type, provider.getTrackName(trackGroup.getTrackFormat(j)));
                item.setAdaptive(trackGroup.isAdaptiveSupported());
                item.setSelected(trackGroup.isTrackSelected(j));
                item.setPlayer(player.getPlayer());
                item.setGroup(i);
                item.setTrack(j);
                items.add(item);
            }
        }
    }

    private void addIjkTrack(List<Track> items) {
        if (player.ijk() == null) return;
        int track = player.ijk().getSelectedTrack(type);
        List<ITrackInfo> trackInfos = player.ijk().getTrackInfo();
        if (trackInfos == null) return;
        for (int i = 0; i < trackInfos.size(); i++) {
            ITrackInfo trackInfo = trackInfos.get(i);
            if (trackInfo == null || trackInfo.getTrackType() != type) continue;
            Track item = new Track(type, provider.getTrackName(trackInfo));
            item.setPlayer(player.getPlayer());
            item.setSelected(track == i);
            item.setTrack(i);
            items.add(item);
        }
    }

    @Override
    public void onItemClick(Track item) {
        if (!ownsPlayback()) { dismiss(); return; }
        if (listener != null) listener.onTrackClick(item);
        player.setTrack(Arrays.asList(item));
        if (item.isAdaptive()) return;
        dismiss();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || requestCode != FileChooser.REQUEST_PICK_FILE
                || data == null || data.getData() == null || !ownsPlayback()) return;
        player.setSub(Sub.from(FileChooser.getPathFromUri(getContext(), data.getData())));
        dismiss();
    }

    public interface Listener {

        void onTrackClick(Track item);

        void onSubtitleClick();
    }

    public interface ChooserListener {

        void showChooser(TrackDialog dialog);
    }
}
