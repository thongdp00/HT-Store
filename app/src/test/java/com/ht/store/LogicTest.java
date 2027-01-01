package com.ht.store;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;

import org.junit.Test;

public class LogicTest {
    private static final String[] ARM32 = {"armeabi-v7a", "armeabi"};

    @Test
    public void picksDeviceAbi() {
        assertEquals(Arrays.asList("base.apk", "config.armeabi_v7a.apk", "config.vi.apk"),
                SplitSelector.select(Arrays.asList("base.apk", "config.arm64_v8a.apk",
                        "config.armeabi_v7a.apk", "config.vi.apk", "icon.png"), ARM32));
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsWrongCpu() {
        SplitSelector.select(Arrays.asList("base.apk", "config.x86.apk"), ARM32);
    }

    @Test
    public void handlesBundletoolApks() {
        assertEquals(Arrays.asList("splits/base-master_2.apk", "splits/base-armeabi_v7a.apk"),
                SplitSelector.select(Arrays.asList("toc.pb", "splits/base-master.apk",
                        "splits/base-master_2.apk", "splits/base-armeabi_v7a.apk",
                        "splits/base-x86_64.apk", "standalones/standalone-hdpi.apk"), ARM32));
    }

    @Test
    public void keepsX8664() {
        assertEquals(Arrays.asList("splits/base-master.apk", "splits/base-x86_64.apk"),
                SplitSelector.select(Arrays.asList("splits/base-master.apk", "splits/base-x86.apk",
                        "splits/base-x86_64.apk"), new String[]{"x86_64", "x86"}));
    }

    @Test
    public void sanitizesNames() {
        assertEquals("a.apk", UploadServer.safeName("../../a.apk"));
        assertEquals("game.apk+", UploadServer.safeName("game.apk+"));
        assertNull(UploadServer.safeName("a.exe"));
    }
}
