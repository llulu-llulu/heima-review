package com.hmdp.utils;

public class SystemConstants {
    /**
     * 图片上传目录：优先读取环境变量 UPLOAD_DIR，默认使用相对路径 ./uploads
     * 生产环境请设置 UPLOAD_DIR 环境变量指向 nginx 静态资源目录
     */
    public static final String IMAGE_UPLOAD_DIR = System.getenv("UPLOAD_DIR") != null
            ? System.getenv("UPLOAD_DIR")
            : "./uploads";
    public static final String USER_NICK_NAME_PREFIX = "user_";
    public static final int DEFAULT_PAGE_SIZE = 5;
    public static final int MAX_PAGE_SIZE = 10;
}
