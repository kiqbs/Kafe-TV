#!/usr/bin/env python3
"""
Ultra-low-latency Windows desktop streamer (1080p 60fps H.264) for Free My TV's "Monitor" screen.
Uses DirectX Desktop Duplication (ddagrab) when available, zero-lookahead x264 encoding (max_num_reorder_frames=0),
exact FLV frame packetization, and a drop-stale frame sender so latency never accumulates.
"""

import os
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

STREAM_PORT = 5500
DISCOVERY_PORT = 5501


def find_ffmpeg():
    path = shutil.which("ffmpeg")
    if path:
        return path
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except ImportError:
        pass
    local_appdata = os.environ.get("LOCALAPPDATA", "")
    user_profile = os.environ.get("USERPROFILE", "")
    candidates = [
        os.path.join(local_appdata, "Microsoft", "WinGet", "Links", "ffmpeg.exe"),
        os.path.join(user_profile, "scoop", "shims", "ffmpeg.exe"),
        r"C:\ProgramData\chocolatey\bin\ffmpeg.exe",
        r"C:\ffmpeg\bin\ffmpeg.exe",
    ]
    winget_pkgs = os.path.join(local_appdata, "Microsoft", "WinGet", "Packages")
    if os.path.isdir(winget_pkgs):
        for root, _, files in os.walk(winget_pkgs):
            if "ffmpeg.exe" in files:
                candidates.insert(0, os.path.join(root, "ffmpeg.exe"))
    for c in candidates:
        if c and os.path.isfile(c):
            return c
    try:
        print("Baixando componente de vídeo (imageio-ffmpeg) na primeira execução...")
        subprocess.check_call([sys.executable, "-m", "pip", "install", "--quiet", "imageio-ffmpeg"])
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


def local_broadcast_addresses():
    addrs = {"255.255.255.255"}
    try:
        host_ips = socket.gethostbyname_ex(socket.gethostname())[2]
        for ip in host_ips:
            parts = ip.split(".")
            if len(parts) == 4 and not ip.startswith("127."):
                addrs.add(f"{parts[0]}.{parts[1]}.{parts[2]}.255")
    except Exception:
        pass
    return list(addrs)


def discover_tv(timeout_s=15.0):
    print("Procurando TV com a tela 'Monitor' aberta na rede Wi-Fi...")
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.settimeout(0.5)
    payload = b"FREEMYTV_MONITOR_DISCOVER"
    deadline = time.time() + timeout_s
    bcasts = local_broadcast_addresses()

    try:
        while time.time() < deadline:
            for addr in bcasts:
                try:
                    sock.sendto(payload, (addr, DISCOVERY_PORT))
                except Exception:
                    pass
            try:
                data, (ip, _) = sock.recvfrom(512)
                text = data.decode("utf-8", errors="replace").strip()
                if text.startswith("FREEMYTV_MONITOR_HERE:"):
                    parts = text.split(":", 2)
                    port = int(parts[1]) if len(parts) > 1 else STREAM_PORT
                    name = parts[2] if len(parts) > 2 else ip
                    return ip, port, name
            except socket.timeout:
                continue
    finally:
        sock.close()
    return None, None, None


def supports_ddagrab(ffmpeg):
    """Checks if DirectX Desktop Duplication API (ddagrab) works on the current interactive desktop."""
    try:
        cmd = [
            ffmpeg, "-hide_banner", "-loglevel", "error",
            "-f", "lavfi", "-i", "ddagrab=framerate=60:draw_mouse=1,hwdownload,format=bgra",
            "-frames:v", "1", "-f", "null", "-"
        ]
        res = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=3)
        return res.returncode == 0
    except Exception:
        return False


def avcc_config_to_annexb(avcc):
    if len(avcc) < 11:
        return None
    sps_len = (avcc[6] << 8) | avcc[7]
    if 8 + sps_len + 3 > len(avcc):
        return None
    pps_len = (avcc[8 + sps_len + 1] << 8) | avcc[8 + sps_len + 2]
    if 8 + sps_len + 3 + pps_len > len(avcc):
        return None
    sps = avcc[8 : 8 + sps_len]
    pps = avcc[8 + sps_len + 3 : 8 + sps_len + 3 + pps_len]
    return b"\x00\x00\x00\x01" + sps + b"\x00\x00\x00\x01" + pps


def avcc_frame_to_annexb(data):
    out = bytearray()
    pos = 0
    n = len(data)
    while pos + 4 <= n:
        nal_len = struct.unpack_from(">I", data, pos)[0]
        pos += 4
        if nal_len <= 0 or pos + nal_len > n:
            break
        out += b"\x00\x00\x00\x01"
        out += data[pos : pos + nal_len]
        pos += nal_len
    return bytes(out)


def read_exact(stream, n):
    buf = bytearray()
    while len(buf) < n:
        chunk = stream.read(n - len(buf))
        if not chunk:
            return None
        buf += chunk
    return bytes(buf)


def stream_desktop(ffmpeg, ip, port, tv_name):
    use_dda = supports_ddagrab(ffmpeg)
    capture_name = "DirectX GPU (ddagrab)" if use_dda else "GDI (gdigrab)"
    print(f"Conectando a '{tv_name}' ({ip}:{port}) [{capture_name} + x264 zerolatency]...")

    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 256 * 1024)
    sock.settimeout(5.0)
    sock.connect((ip, port))
    sock.settimeout(None)

    if use_dda:
        input_args = [
            "-f", "lavfi",
            "-i", "ddagrab=framerate=60:draw_mouse=1,hwdownload,format=bgra,scale=1920:1080:flags=neighbor,format=yuv420p"
        ]
    else:
        input_args = [
            "-probesize", "32", "-analyzeduration", "0", "-fflags", "nobuffer",
            "-f", "gdigrab", "-framerate", "60", "-draw_mouse", "1", "-i", "desktop",
            "-vf", "scale=1920:1080:flags=neighbor,format=yuv420p"
        ]

    cmd = [
        ffmpeg,
        "-hide_banner", "-loglevel", "error",
        "-fflags", "nobuffer", "-flags", "low_delay",
        *input_args,
        "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
        "-x264-params", "sliced-threads=0:bframes=0:rc-lookahead=0:sync-lookahead=0:crf=23:vbv-maxrate=6000:vbv-bufsize=300:keyint=120",
        "-flush_packets", "1",
        "-f", "flv", "pipe:1",
    ]

    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, bufsize=0)
    print("Transmitindo tela em 1080p 60fps com latência zero! (Aperte Home/Voltar na TV ou Ctrl+C aqui para encerrar)")

    cond = threading.Condition()
    state = {"alive": True, "config": None, "frame": None, "is_key": False}

    def sender_loop():
        try:
            while True:
                with cond:
                    while state["alive"] and state["config"] is None and state["frame"] is None:
                        cond.wait(timeout=0.5)
                    if not state["alive"]:
                        break
                    cfg = state["config"]
                    state["config"] = None
                    frm = state["frame"]
                    state["frame"] = None
                if cfg is not None:
                    sock.sendall(struct.pack(">BI", 0, len(cfg)) + cfg)
                if frm is not None:
                    sock.sendall(struct.pack(">BI", 1, len(frm)) + frm)
        except Exception:
            with cond:
                state["alive"] = False
                cond.notify_all()

    sender = threading.Thread(target=sender_loop, daemon=True)
    sender.start()

    try:
        # Skip 9-byte FLV header + 4-byte initial PreviousTagSize
        if not read_exact(proc.stdout, 13):
            return
        while True:
            with cond:
                if not state["alive"]:
                    break
            tag_hdr = read_exact(proc.stdout, 11)
            if not tag_hdr:
                break
            tag_type = tag_hdr[0]
            data_size = (tag_hdr[1] << 16) | (tag_hdr[2] << 8) | tag_hdr[3]
            payload = read_exact(proc.stdout, data_size + 4)  # +4 for PreviousTagSize
            if not payload:
                break
            if tag_type != 9 or data_size <= 5:
                continue
            frame_type = (payload[0] >> 4) & 0x0F
            avc_type = payload[1]
            avcc_body = payload[5:data_size]

            if avc_type == 0:
                annexb = avcc_config_to_annexb(avcc_body)
                if annexb:
                    with cond:
                        state["config"] = annexb
                        cond.notify()
            elif avc_type == 1:
                annexb = avcc_frame_to_annexb(avcc_body)
                if annexb:
                    is_key = (frame_type == 1)
                    with cond:
                        # Never overwrite an unsent IDR keyframe with a P-frame
                        if state["frame"] is None or is_key or not state["is_key"]:
                            state["frame"] = annexb
                            state["is_key"] = is_key
                            cond.notify()
    except KeyboardInterrupt:
        print("\nTransmissão encerrada pelo usuário.")
    finally:
        with cond:
            state["alive"] = False
            cond.notify_all()
        try:
            sock.close()
        except Exception:
            pass
        try:
            proc.terminate()
            proc.wait(timeout=2)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass
        print("Conexão encerrada.")


def main():
    ffmpeg = find_ffmpeg()
    if not ffmpeg:
        print("Erro: 'ffmpeg' não encontrado no Windows.")
        sys.exit(1)

    if len(sys.argv) > 1:
        ip = sys.argv[1].strip()
        port = STREAM_PORT
        if ":" in ip:
            ip, p = ip.rsplit(":", 1)
            port = int(p)
        tv_name = ip
    else:
        ip, port, tv_name = discover_tv()
        if not ip:
            print("Nenhuma TV com a tela 'Monitor' aberta foi encontrada na rede.")
            print("Dica: Clique no botão 'Monitor' no topo do Free My TV na sua TV primeiro!")
            sys.exit(1)

    stream_desktop(ffmpeg, ip, port, tv_name)


if __name__ == "__main__":
    main()
