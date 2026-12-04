package com.rtb.common;

/**
 * 请求原始画像值 -> ad_target.dim_value 的映射。
 *
 * <p>放服务端而不是让调用方传分桶值，是为了让 ad_target 的口径有唯一来源；
 * 分桶边界必须与 sql/seed.sql 一致，否则会出现“数据有、检索不到”。
 *
 * <p>注意：seed 目前只铺了 18-24 / 25-30 / 31-35 / 36-40 四个桶，
 * 41 岁以上的请求会正常映射（41-45 等），但命中为空 —— M2 正好用来验证 hasAd=false 分支。
 */
public final class TargetingMapper {

    private TargetingMapper() {
    }

    private static final int[] AGE_LOW = {18, 25, 31, 36, 41, 46, 51};
    private static final int[] AGE_HIGH = {25, 31, 36, 41, 46, 51, Integer.MAX_VALUE};
    private static final String[] AGE_BUCKET = {
            "18-24", "25-30", "31-35", "36-40", "41-45", "46-50", "51+"};

    /** 年龄转年龄段；超出范围归到最近桶，不返回 null（age 为 null 时返回 null）。 */
    public static String toAgeBucket(Integer age) {
        if (age == null) {
            return null;
        }
        for (int i = 0; i < AGE_LOW.length; i++) {
            if (age >= AGE_LOW[i] && age < AGE_HIGH[i]) {
                return AGE_BUCKET[i];
            }
        }
        return age < AGE_LOW[0] ? AGE_BUCKET[0] : AGE_BUCKET[AGE_BUCKET.length - 1];
    }

    /** 性别码转 ad_target 取值：1 -> male，2 -> female，其余 -> unknown。 */
    public static String toGender(Integer gender) {
        if (gender == null) {
            return null;
        }
        return switch (gender) {
            case 1 -> "male";
            case 2 -> "female";
            default -> "unknown";
        };
    }
}
