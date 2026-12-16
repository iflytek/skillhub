package com.iflytek.skillhub.auth.connection.dingtalk;

/** A DingTalk protocol failure with a stable, non-secret error code. */
public class DingTalkProtocolException extends RuntimeException {
    public DingTalkProtocolException(String code) {
        super(code);
    }
}
