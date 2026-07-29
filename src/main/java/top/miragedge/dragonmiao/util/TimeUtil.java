package top.miragedge.dragonmiao.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 时间格式化工具
 */
public final class TimeUtil {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter TIMESTAMP_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZONE);

    private TimeUtil() {}

    /**
     * 将秒数格式化为 "X分Y秒" / "X时Y分Z秒" / "X秒"
     */
    public static String formatDuration(long seconds) {
        if (seconds < 0) seconds = 0;
        if (seconds < 60) {
            return seconds + "秒";
        }
        long minutes = seconds / 60;
        long remainSec = seconds % 60;
        if (minutes < 60) {
            return minutes + "分" + remainSec + "秒";
        }
        long hours = minutes / 60;
        long remainMin = minutes % 60;
        return hours + "时" + remainMin + "分" + remainSec + "秒";
    }

    /**
     * 将毫秒时间戳格式化为 "yyyy-MM-dd HH:mm"
     */
    public static String formatTimestamp(long millis) {
        return TIMESTAMP_FMT.format(Instant.ofEpochMilli(millis));
    }

    /**
     * 计算两个时间戳之间的秒数 (end - start), 自动处理负值
     */
    public static long diffSeconds(long startMillis, long endMillis) {
        long diff = (endMillis - startMillis) / 1000L;
        return Math.max(0, diff);
    }
}
