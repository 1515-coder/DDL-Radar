package cn.ddlradar.mobile;

final class UpdateNotice {
    private UpdateNotice() {}

    static boolean needed(int previous, int current, boolean upgraded) {
        return previous < current && (previous > 0 || upgraded);
    }
}
