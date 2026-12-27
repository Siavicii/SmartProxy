package com.smart.proxy

import java.io.OutputStream
import java.util.Locale
import java.util.UUID

/** Local setup endpoints: PAC file, setup page, Windows bat, Apple profile. */
object SetupPages {
    fun serveNotFound(context: android.content.Context, httpPort: Int, socksPort: Int, clientOut: OutputStream) {
        val body = "SmartProxy: Endpoint not found."
        val headers = "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.flush()
    }

    fun servePacFile(context: android.content.Context, httpPort: Int, socksPort: Int, clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacScript = SmartAiEngine.generatePacScript(context, ip, httpPort)
        val pacBytes = pacScript.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/x-ns-proxy-autoconfig\r\n" +
            "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
            "Content-Length: ${pacBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(pacBytes)
        clientOut.flush()
    }

    fun serveSetupHtml(context: android.content.Context, httpPort: Int, socksPort: Int, clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>SmartProxy v2.0 Setup</title>
            <style>body{background:#000;color:#fff;font-family:sans-serif;text-align:center;padding:28px 16px}
            .card{background:#111;border:1px solid #222;border-radius:18px;padding:24px;max-width:480px;margin:auto}
            .btn{display:block;background:#C6FF00;color:#000;padding:14px 20px;border-radius:28px;text-decoration:none;font-weight:bold;margin:12px 0}
            .btn-apple{background:#fff;color:#000}
            code{background:#1e1e1e;padding:4px 8px;border-radius:6px;color:#C6FF00;word-break:break-all}</style></head>
            <body><div class="card"><h2>SmartProxy v2.0 Quick Setup</h2>
            <p>HTTP Proxy: <code>$ip:$httpPort</code></p>
            <p>SOCKS5 Proxy: <code>$ip:$socksPort</code></p>
            <p>Smart PAC URL: <code>http://$ip:$httpPort/proxy.pac</code></p>
            <a class="btn" href="/windows.bat">💻 Windows 1-Click Setup (.bat)</a>
            <a class="btn btn-apple" href="/apple.mobileconfig">🍎 iPhone / iPad / Mac 1-Click Profile</a>
            <p style="color:#888;font-size:12px">On iOS/macOS: tap the Apple button, then go to Settings &rarr; Profile Downloaded &rarr; Install to enable Smart PAC automatically.</p>
            </div></body></html>
        """.trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(bytes)
        clientOut.flush()
    }

    fun serveWindowsBat(context: android.content.Context, httpPort: Int, socksPort: Int, clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacUrl = "http://$ip:$httpPort/proxy.pac"
        val bat = """
            @echo off
            title SmartProxy Windows Setup
            echo ========================================
            echo   SmartProxy 1-Click Windows Setup
            echo ========================================
            echo 1. Enable Smart PAC (Bypass Iranian/Office sites)
            echo 2. Disable Proxy (Restore Direct Internet)
            set /p ch=Choose [1 or 2]: 
            if "%ch%"=="1" (
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v AutoConfigURL /t REG_SZ /d "$pacUrl" /f
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v ProxyEnable /t REG_DWORD /d 0 /f
                echo Smart PAC enabled: $pacUrl
            ) else (
                reg delete "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v AutoConfigURL /f 2>nul
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v ProxyEnable /t REG_DWORD /d 0 /f
                echo Proxy disabled.
            )
            pause
        """.trimIndent().replace("\n", "\r\n")
        val bytes = bat.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=\"SmartProxy-Windows-Setup.bat\"\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(bytes)
        clientOut.flush()
    }

    /**
     * Generates a standards-compliant Apple Configuration Profile (.mobileconfig) so iPhone, iPad,
     * and macOS users can install Smart PAC split-tunneling in 1 click without manual typing.
     */
    fun serveAppleMobileConfig(context: android.content.Context, httpPort: Int, socksPort: Int, clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacUrl = "http://$ip:$httpPort/proxy.pac"
        val rootUuid = UUID.nameUUIDFromBytes("smartproxy-profile-$ip:$httpPort".toByteArray()).toString().uppercase(Locale.US)
        val payloadUuid = UUID.nameUUIDFromBytes("smartproxy-payload-$ip:$httpPort".toByteArray()).toString().uppercase(Locale.US)

        val mobileConfig = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>PayloadContent</key>
                <array>
                    <dict>
                        <key>PayloadDescription</key>
                        <string>Configures SmartProxy Automatic Split-Tunneling PAC ($ip:$httpPort)</string>
                        <key>PayloadDisplayName</key>
                        <string>SmartProxy Smart PAC</string>
                        <key>PayloadIdentifier</key>
                        <string>com.smart.proxy.pac.payload</string>
                        <key>PayloadType</key>
                        <string>com.apple.proxy.http.global</string>
                        <key>PayloadUUID</key>
                        <string>$payloadUuid</string>
                        <key>PayloadVersion</key>
                        <integer>1</integer>
                        <key>ProxyCaptiveLoginAllowed</key>
                        <true/>
                        <key>ProxyPACFallbackAllowed</key>
                        <true/>
                        <key>ProxyPACURL</key>
                        <string>$pacUrl</string>
                        <key>ProxyType</key>
                        <string>Auto</string>
                    </dict>
                </array>
                <key>PayloadDescription</key>
                <string>Routes filtered &amp; sanctioned sites through SmartProxy while bypassing Iranian &amp; local sites directly. Remove anytime in Settings &gt; VPN &amp; Device Management.</string>
                <key>PayloadDisplayName</key>
                <string>SmartProxy ($ip:$httpPort)</string>
                <key>PayloadIdentifier</key>
                <string>com.smart.proxy.pac.profile</string>
                <key>PayloadOrganization</key>
                <string>SmartProxy</string>
                <key>PayloadRemovalDisallowed</key>
                <false/>
                <key>PayloadType</key>
                <string>Configuration</string>
                <key>PayloadUUID</key>
                <string>$rootUuid</string>
                <key>PayloadVersion</key>
                <integer>1</integer>
            </dict>
            </plist>
        """.trimIndent()

        val bytes = mobileConfig.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/x-apple-aspen-config; charset=utf-8\r\n" +
            "Content-Disposition: attachment; filename=\"SmartProxy-Apple.mobileconfig\"\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(bytes)
        clientOut.flush()
    }

}
