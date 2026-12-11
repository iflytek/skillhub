package com.iflytek.skillhub.auth.connection.feishu;

/** A Feishu protocol failure with a stable, non-secret error code. */
public class FeishuProtocolException extends RuntimeException {
    public FeishuProtocolException(String code) {
        super(code);
    }
}
