package com.rtb.mapper;

import com.rtb.entity.Ad;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AdMapper {

    /**
     * 候选检索：定向过滤与排序全部下推 SQL。
     *
     * @param region       地域编码（dim_type=1 的 dim_value）
     * @param ageBucket    年龄段（dim_type=2 的 dim_value，由调用方分桶）
     * @param gender       性别取值 male/female/unknown（dim_type=3 的 dim_value）
     * @param categoryCode 行业类目（ad 表列，非倒排维度）
     */
    List<Ad> findCandidates(@Param("region") String region,
                            @Param("ageBucket") String ageBucket,
                            @Param("gender") String gender,
                            @Param("categoryCode") String categoryCode,
                            @Param("limit") int limit);
}
