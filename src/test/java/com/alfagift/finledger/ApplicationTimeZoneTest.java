package com.alfagift.finledger;

import org.junit.jupiter.api.Test;

import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApplicationTimeZoneTest {

    @Test
    void aplikasiBerjalanDalamUtcApaPunZonaWaktuMesinnya() throws Exception {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jakarta"));
            // Loader baru agar static initializer pasti berjalan di dalam test ini.
            try (var loader = new java.net.URLClassLoader(
                    new java.net.URL[] {FinLedgerEngineApplication.class.getProtectionDomain()
                            .getCodeSource().getLocation()}, null) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    return name.equals(FinLedgerEngineApplication.class.getName())
                            ? super.findClass(name)
                            : FinLedgerEngineApplication.class.getClassLoader().loadClass(name);
                }
            }) {
                Class.forName(FinLedgerEngineApplication.class.getName(), true, loader);
            }
            assertEquals("UTC", TimeZone.getDefault().getID());
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
