package com.treeyh.raindrop.utils;

import lombok.extern.slf4j.Slf4j;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description: 网络帮助类
 * @create: 2023-04-07 09:20
 * @email: tree@ejyi.com
 **/
@Slf4j
public class NetworkUtils {

    private final static String LOOP_IP = "127.0.0.1";

    /**
     * 获取内网IP地址和Mac
     *
     * @return 字符串数组，索引0 为IP；索引1 为 mac地址
     */
    public static String[] getLocalIpAndMac() {
        String[] ss = new String[]{LOOP_IP, ""};
        try {
            InetAddress candidateAddress = null;

            Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();
            while (networkInterfaces != null && networkInterfaces.hasMoreElements()) {
                NetworkInterface iface = networkInterfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                for (Enumeration<InetAddress> inetAddrs = iface.getInetAddresses(); inetAddrs.hasMoreElements(); ) {
                    InetAddress inetAddr = inetAddrs.nextElement();
                    if (inetAddr.isLoopbackAddress()) {
                        continue;
                    }
                    if (candidateAddress == null && inetAddr instanceof Inet4Address) {
                        candidateAddress = inetAddr;
                    }
                    if (inetAddr.isSiteLocalAddress() && inetAddr instanceof Inet4Address) {
                        String ip = inetAddr.getHostAddress();
                        String mac = getLocalInetMac(inetAddr);
                        if (StrUtils.isNotEmpty(ip) && StrUtils.isNotEmpty(mac)) {
                            ss[0] = ip;
                            ss[1] = mac;
                            return ss;
                        }
                        if (candidateAddress == null) {
                            candidateAddress = inetAddr;
                        }
                    }
                }
            }

            if (candidateAddress != null) {
                String ip = candidateAddress.getHostAddress();
                String mac = getLocalInetMac(candidateAddress);
                if (StrUtils.isNotEmpty(ip)) {
                    ss[0] = ip;
                }
                if (StrUtils.isNotEmpty(mac)) {
                    ss[1] = mac;
                } else if (StrUtils.isNotEmpty(candidateAddress.getHostName())) {
                    ss[1] = candidateAddress.getHostName();
                }
            }
            return ss;
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
        return ss;
    }

    /**
     * 获取InetAddress的mac地址
     */
    public static String getLocalInetMac(InetAddress candidateAddress) {
        if (null == candidateAddress) {
            return "";
        }
        byte[] mac = null;
        try {
            NetworkInterface networkInterface = NetworkInterface.getByInetAddress(candidateAddress);
            if (networkInterface != null) {
                mac = networkInterface.getHardwareAddress();
            }
        } catch (SocketException e) {
            log.error(e.getMessage(), e);
        }
        if (mac == null || mac.length == 0) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < mac.length; i++) {
            if (i != 0) {
                sb.append(":");
            }
            int temp = mac[i] & 0xff;
            String str = Integer.toHexString(temp);
            if (str.length() == 1) {
                sb.append('0').append(str);
            } else {
                sb.append(str);
            }
        }

        return sb.toString();
    }
}
