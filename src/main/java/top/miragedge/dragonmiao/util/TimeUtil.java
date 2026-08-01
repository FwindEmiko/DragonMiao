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
     * 将毫秒时间戳格式化为 "yyyy-MM-dd HH:mm"
     */
    public static String formatTimestamp(long millis) {
        return TIMESTAMP_FMT.format(Instant.ofEpochMilli(millis));
    }
}
