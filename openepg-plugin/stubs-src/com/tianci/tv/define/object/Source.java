package com.tianci.tv.define.object;

public class Source {
    public enum SOURCE_NAME_ENUM { ATV, DTV, DVBC, DTMB, IPLIVE, AV, HDMI, YUV, VGA }

    public SOURCE_NAME_ENUM getSourceNameEnum() { return SOURCE_NAME_ENUM.IPLIVE; }
}