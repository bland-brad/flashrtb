package com.rtb.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 竞价请求。字段含义与后续里程碑保持一致：
 * region 用行政区代码，gender 0=未知 1=男 2=女，age 为整数岁。
 */
public class BidRequest {

    @NotBlank(message = "slotCode 不能为空")
    private String slotCode;

    @NotBlank(message = "region 不能为空")
    private String region;

    @NotNull(message = "age 不能为空")
    @Min(value = 0, message = "age 不能为负")
    @Max(value = 120, message = "age 不能超过 120")
    private Integer age;

    @NotNull(message = "gender 不能为空")
    @Min(value = 0, message = "gender 取值 0/1/2")
    @Max(value = 2, message = "gender 取值 0/1/2")
    private Integer gender;

    @NotBlank(message = "categoryCode 不能为空")
    private String categoryCode;

    public String getSlotCode() {
        return slotCode;
    }

    public void setSlotCode(String slotCode) {
        this.slotCode = slotCode;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public Integer getAge() {
        return age;
    }

    public void setAge(Integer age) {
        this.age = age;
    }

    public Integer getGender() {
        return gender;
    }

    public void setGender(Integer gender) {
        this.gender = gender;
    }

    public String getCategoryCode() {
        return categoryCode;
    }

    public void setCategoryCode(String categoryCode) {
        this.categoryCode = categoryCode;
    }
}
