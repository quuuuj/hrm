package com.qiujie.common.enums;

/**
 * 通用枚举接口
 *
 * @Author qiujie
 * @Date 2022/3/21
 * @Version 1.0
 */

public interface BaseEnum<T>{
    /**
     * 获取编码
     *
     * @return
     */

    Integer getCode();

    /**
     * 消息内容
     *
     * @return
     */
    String getMessage();
}
