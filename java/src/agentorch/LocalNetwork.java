package agentorch;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;

/** Native interface constraints for links declared as same-LAN only. */
final class LocalNetwork {
    static boolean sameSubnet(String target) {
        try {
            InetAddress address=InetAddress.getByName(target);
            if(!(address instanceof Inet4Address))return false;
            byte[] dest=address.getAddress();
            var interfaces=NetworkInterface.getNetworkInterfaces();
            while(interfaces.hasMoreElements()) {
                NetworkInterface adapter=interfaces.nextElement();
                if(!adapter.isUp()||adapter.isLoopback()||adapter.isVirtual()||
                   adapter.getHardwareAddress()==null)continue;
                for(InterfaceAddress candidate:adapter.getInterfaceAddresses()) {
                    if(!(candidate.getAddress() instanceof Inet4Address))continue;
                    byte[] source=candidate.getAddress().getAddress();
                    int prefix=candidate.getNetworkPrefixLength();
                    if(prefix<1||prefix>32)continue;
                    boolean match=true;
                    for(int bit=0;bit<prefix;bit++) {
                        int mask=1<<(7-(bit%8));
                        if((source[bit/8]&mask)!=(dest[bit/8]&mask)){match=false;break;}
                    }
                    if(match)return true;
                }
            }
        }catch(Exception ignored){}
        return false;
    }
}
