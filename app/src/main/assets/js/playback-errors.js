(function () {
    const read = document.getElementById('errors_read');
    const copy = document.getElementById('errors_copy');
    const clear = document.getElementById('errors_clear');
    const output = document.getElementById('errors_text');
    const status = document.getElementById('errors_status');

    function update(clearHistory) {
        if (clearHistory && !window.confirm('清空电视上的播放统计和错误记录？')) return;
        read.disabled = copy.disabled = clear.disabled = true;
        status.textContent = clearHistory ? '正在清空…' : '正在获取…';
        $.ajax({
            url: '/playback-errors',
            type: clearHistory ? 'POST' : 'GET',
            headers: { 'X-TV-Diagnostics': '1' },
            dataType: 'text',
            timeout: 10000
        }).done(function (text) {
            output.value = text;
            output.hidden = !text;
            output.scrollTop = 0;
            status.textContent = text ? '播放统计和最近 20 条错误，新错误在前。含原始地址和请求头，请勿公开分享。'
                : clearHistory ? '已清空' : '暂无记录，请先在电视上播放视频。';
        }).fail(function () {
            status.textContent = '请求失败，请检查电视连接和应用版本。' + (output.value ? '下方仍是上次结果。' : '');
        }).always(function () {
            read.disabled = false;
            copy.disabled = clear.disabled = !output.value;
        });
    }

    read.onclick = function () { update(false); };
    clear.onclick = function () { update(true); };
    copy.onclick = function () {
        // LAN HTTP pages generally cannot use the secure-context Clipboard API.
        output.focus();
        output.select();
        output.setSelectionRange(0, output.value.length);
        let copied = false;
        try { copied = document.execCommand('copy'); } catch (ignored) {}
        status.textContent = copied ? '已复制，内容可能包含令牌，请勿公开分享。' : '已选中，请手动复制。';
    };
})();
