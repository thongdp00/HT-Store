package com.ht.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Chooses which APK entries of an APKS / XAPK / APKM bundle to install on this device. */
final class SplitSelector {
    private static final String[] ABIS = {"arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86"};
    private static final Pattern VARIANT = Pattern.compile("^(.*?)(?:_(\\d+))?\\.apk$");

    private SplitSelector() {}

    static List<String> select(List<String> entries, String[] deviceAbis) {
        List<String> apks = new ArrayList<>();
        boolean hasSplitsDir = false;
        for (String e : entries) {
            String lower = e.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".apk")) continue;
            if (lower.equals("universal.apk")) {
                List<String> one = new ArrayList<>();
                one.add(e);
                return one;
            }
            if (lower.startsWith("splits/")) hasSplitsDir = true;
            apks.add(e);
        }

        // bundletool .apks: keep splits/ only, and one variant of each split.
        if (hasSplitsDir) {
            Map<String, String> best = new LinkedHashMap<>();
            Map<String, Integer> version = new LinkedHashMap<>();
            for (String e : apks) {
                if (!e.toLowerCase(Locale.ROOT).startsWith("splits/")) continue;
                Matcher m = VARIANT.matcher(e.toLowerCase(Locale.ROOT));
                if (!m.matches()) continue;
                // "x86_64" ends in digits but is not a variant suffix.
                String key = m.group(1);
                int v = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
                if (key.endsWith("x86") && "64".equals(m.group(2))) {
                    key = key + "_64";
                    v = 1;
                }
                if (!version.containsKey(key) || v > version.get(key)) {
                    version.put(key, v);
                    best.put(key, e);
                }
            }
            apks = new ArrayList<>(best.values());
        }

        // Keep native-code splits for one ABI: the device's most preferred one.
        String chosen = null;
        boolean anyAbiSplit = false;
        for (String e : apks) if (abiOf(e) != null) anyAbiSplit = true;
        if (!anyAbiSplit) return apks;
        for (String abi : deviceAbis) {
            String wanted = abi.replace('-', '_').toLowerCase(Locale.ROOT);
            for (String e : apks) {
                if (wanted.equals(abiOf(e))) {
                    chosen = wanted;
                    break;
                }
            }
            if (chosen != null) break;
        }
        if (chosen == null) {
            throw new IllegalStateException("Gói này không hỗ trợ CPU của thiết bị");
        }
        List<String> out = new ArrayList<>();
        for (String e : apks) {
            String abi = abiOf(e);
            if (abi == null || abi.equals(chosen)) out.add(e);
        }
        return out;
    }

    /** ABI named by a split file, e.g. "split_config.armeabi_v7a.apk"; null if none. */
    static String abiOf(String entry) {
        String n = entry.toLowerCase(Locale.ROOT);
        n = n.substring(n.lastIndexOf('/') + 1).replace('-', '_');
        for (String abi : ABIS) {
            if (n.matches(".*(config\\.|base_)" + abi + "(_\\d+)?\\.apk")) return abi;
        }
        return null;
    }
}
