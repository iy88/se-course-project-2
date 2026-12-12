package io.github.iy88.project2.redis;

import static org.assertj.core.api.Assertions.assertThat;

import io.netty.resolver.dns.DnsServerAddressStreamProviders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.MAC)
class MacOsDnsResolverTest {
    @Test
    void selectsNativeResolverWithoutFallingBack() {
        assertThat(DnsServerAddressStreamProviders.platformDefault().getClass().getName())
                .isEqualTo("io.netty.resolver.dns.macos.MacOSDnsServerAddressStreamProvider");
    }
}
