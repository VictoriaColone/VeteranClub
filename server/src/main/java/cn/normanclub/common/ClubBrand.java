package cn.normanclub.common;

import java.util.List;

public final class ClubBrand {
    public static final String NAME = "君茂竞技";
    public static final String WELCOME_SUBTITLE = "欢迎加入" + NAME;
    private static final List<String> FORMER_NAMES = List.of("君茂电竞", "君茂部落", "诺曼部落");
    private static final String TITLE_SEPARATOR = " · ";

    private ClubBrand() { }

    public static String catalogSeller(String name) {
        return name != null && FORMER_NAMES.contains(name) ? NAME : name;
    }

    public static String catalogTitle(String title) {
        if (title == null) return null;
        int separator = title.indexOf(TITLE_SEPARATOR);
        if (separator < 0 || !FORMER_NAMES.contains(title.substring(0, separator))) return title;
        return NAME + title.substring(separator);
    }

    public static String profileSubtitle(String subtitle) {
        for (String name : FORMER_NAMES) {
            if (("欢迎加入" + name).equals(subtitle)) return WELCOME_SUBTITLE;
        }
        return subtitle;
    }
}
