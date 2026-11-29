package com.lunarboreal.creator;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

enum CreatorPlatform {
    DOUYIN("douyin", "抖音",
            Set.of("douyin.com", "www.douyin.com", "m.douyin.com"),
            "/user/[A-Za-z0-9_-]+/?", Set.of("v.douyin.com"), "/[A-Za-z0-9_-]+/?"),
    BILIBILI("bilibili", "哔哩哔哩",
            Set.of("space.bilibili.com", "m.bilibili.com"),
            "/(?:space/)?[0-9]+(?:/(?:video|upload))?/?", Set.of("b23.tv"), "/[A-Za-z0-9_-]+/?"),
    XIAOHONGSHU("xiaohongshu", "小红书",
            Set.of("xiaohongshu.com", "www.xiaohongshu.com", "m.xiaohongshu.com"),
            "/user/profile/[A-Za-z0-9_-]+/?", Set.of("xhslink.com", "www.xhslink.com"), "/(?:a|m)/[A-Za-z0-9_-]+/?"),
    WECHAT_CHANNELS("wechat-channels", "微信视频号",
            Set.of("channels.weixin.qq.com"),
            "/(?:finder-preview|web)/pages/profile/?", Set.of("weixin.qq.com"), "/sph/[A-Za-z0-9_-]+/?");

    static final int MAX_LINK_LENGTH = 2048;
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\\p{Z}\\p{IsHan}<>\"“”‘’【】()\\[\\]，。；！？、]+");

    private final String id;
    private final String label;
    private final Set<String> homepageHosts;
    private final Pattern homepagePath;
    private final Set<String> shareHosts;
    private final Pattern sharePath;

    CreatorPlatform(String id, String label, Set<String> homepageHosts, String homepagePath,
                    Set<String> shareHosts, String sharePath) {
        this.id = id;
        this.label = label;
        this.homepageHosts = homepageHosts;
        this.homepagePath = Pattern.compile(homepagePath);
        this.shareHosts = shareHosts;
        this.sharePath = Pattern.compile(sharePath);
    }

    String id() { return id; }
    String label() { return label; }

    static CreatorPlatform byId(String id) {
        return Arrays.stream(values()).filter(platform -> platform.id.equals(id)).findFirst()
                .orElseThrow(() -> CreatorApplication.problem("platform"));
    }

    String homepage(String sharedText) {
        if (sharedText == null || sharedText.length() > MAX_LINK_LENGTH) throw CreatorApplication.problem("homepage");
        var matcher = URL.matcher(sharedText);
        if (!matcher.find()) throw CreatorApplication.problem("homepage");
        String url = matcher.group().replaceFirst("[.,;:!?]+$", "");
        if (matcher.find()) throw CreatorApplication.problem("homepage");

        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException invalid) {
            throw CreatorApplication.problem("homepage");
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() != -1) {
            throw CreatorApplication.problem("homepage");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath();
        if (homepageHosts.contains(host) && homepagePath.matcher(path).matches()
                || shareHosts.contains(host) && sharePath.matcher(path).matches()) {
            return uri.toASCIIString();
        }
        throw CreatorApplication.problem("homepage");
    }
}
