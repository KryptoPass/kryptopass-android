#!/usr/bin/env python3
import argparse
import asyncio
import os
import re
import shutil
import subprocess
import sys
import time

ADB = os.environ.get("ADB", "adb")
DEFAULT_SCAN = "5555,30000-49999"

def run(args, timeout=20):
    try:
        proc = subprocess.run(
            [ADB, *args],
            capture_output=True,
            text=True,
            timeout=timeout,
        )
    except FileNotFoundError:
        sys.exit("adb no está instalado o no está en PATH")
    except subprocess.TimeoutExpired:
        return 124, "", "timeout"
    return proc.returncode, proc.stdout.strip(), proc.stderr.strip()

def parse_ports(spec):
    ports = set()
    for item in spec.split(","):
        item = item.strip()
        if not item:
            continue
        if "-" in item:
            start, end = item.split("-", 1)
            a, b = int(start), int(end)
            if a > b:
                a, b = b, a
            ports.update(range(a, b + 1))
        else:
            ports.add(int(item))
    return sorted(ports)

def mdns_services(ip):
    code, out, err = run(["mdns", "services"], timeout=8)
    if code != 0:
        return []
    services = []
    for line in out.splitlines():
        if "_adb" not in line:
            continue
        parts = line.split()
        match = re.search(r"(\d{1,3}(?:\.\d{1,3}){3}):(\d+)", line)
        if len(parts) < 2 or not match:
            continue
        host, port = match.group(1), int(match.group(2))
        if not ip or host == ip:
            services.append((parts[0], host, port))
    return services

def mdns_ports(ip):
    return sorted({port for _, _, port in mdns_services(ip)})

async def probe(ip, port, sem, timeout, found):
    async with sem:
        try:
            _, writer = await asyncio.wait_for(
                asyncio.open_connection(ip, port), timeout
            )
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            found.append(port)
        except (OSError, asyncio.TimeoutError):
            pass

async def scan_async(ip, ports, concurrency, timeout):
    sem = asyncio.Semaphore(concurrency)
    found = []
    await asyncio.gather(
        *(probe(ip, port, sem, timeout, found) for port in ports)
    )
    return sorted(found)

def scan(ip, ports, concurrency, timeout):
    return asyncio.run(scan_async(ip, ports, concurrency, timeout))

def state_of(serial):
    code, out, err = run(["-s", serial, "get-state"], timeout=5)
    if code == 0:
        return out.strip()
    return (err or out).strip()

def device_serial(ip):
    code, out, err = run(["devices", "-l"], timeout=8)
    if code != 0:
        return None
    connected = {
        parts[0]
        for line in out.splitlines()
        if len(parts := line.split()) >= 2 and parts[1] == "device"
    }
    for serial in connected:
        if serial.startswith(ip + ":"):
            return serial
    for serial, host, _ in mdns_services(ip):
        if host == ip and serial in connected:
            return serial
    return None

def try_connect(ip, ports):
    for port in ports:
        serial = f"{ip}:{port}"
        code, out, err = run(["connect", serial], timeout=8)
        text = (out + " " + err).lower()
        if "failed" in text or "cannot" in text:
            print(f"  {serial}: {out or err}")
            continue
        state = state_of(serial)
        if state == "device":
            print(f"  {serial}: device")
            return serial
        print(f"  {serial}: {state or 'sin respuesta'}")
        run(["disconnect", serial], timeout=5)
    return None

def pair(ip, ports, code):
    for port in ports:
        serial = f"{ip}:{port}"
        print(f"Intentando emparejar {serial}...")
        status, out, err = run(["pair", serial, code], timeout=25)
        text = out + "\n" + err
        if "Successfully paired" in text:
            print(f"Emparejado: {serial}")
            return True
        print(f"  no: {out or err}")
    return False

def discover(ip, args, force_scan=False):
    ports = [] if args.no_mdns else mdns_ports(ip)
    if ports:
        print(f"mDNS: {', '.join(map(str, ports))}")
    if not ports or force_scan:
        if args.no_scan:
            return ports
        wanted = parse_ports(args.scan)
        print(f"Escaneando {len(wanted)} puertos en {ip}...")
        scanned = scan(ip, wanted, args.concurrency, args.timeout)
        ports = sorted(set(ports) | set(scanned))
        print(f"Abiertos: {', '.join(map(str, ports)) or 'ninguno'}")
    return ports

def find(ip, args, quiet=False):
    serial = device_serial(ip)
    if serial:
        if not quiet:
            print(f"Ya conectado: {serial}")
        return serial

    ports = [] if args.no_mdns else mdns_ports(ip)
    scanned = False
    if ports:
        print(f"mDNS: {', '.join(map(str, ports))}")
    elif not args.no_scan:
        wanted = parse_ports(args.scan)
        print(f"Escaneando {len(wanted)} puertos en {ip}...")
        ports = scan(ip, wanted, args.concurrency, args.timeout)
        scanned = True
        print(f"Abiertos: {', '.join(map(str, ports)) or 'ninguno'}")

    if ports:
        serial = try_connect(ip, ports)
        if serial:
            return serial

    if ports and not scanned and not args.no_scan:
        wanted = parse_ports(args.scan)
        print(f"Escaneando {len(wanted)} puertos en {ip}...")
        ports = scan(ip, wanted, args.concurrency, args.timeout)
        print(f"Abiertos: {', '.join(map(str, ports)) or 'ninguno'}")
        serial = try_connect(ip, ports)
        if serial:
            return serial

    return None

def main():
    parser = argparse.ArgumentParser(
        description="Descubre, empareja y reconecta un Android por ADB Wi-Fi."
    )
    parser.add_argument("ip", nargs="?", default=os.environ.get("ADB_WIFI_IP"),
                        help="IP del teléfono; por defecto ADB_WIFI_IP")
    parser.add_argument("--pair-code", metavar="CODE",
                        help="código de 6 dígitos de Wireless debugging")
    parser.add_argument("--scan", default=DEFAULT_SCAN,
                        help=f"puertos/rangos separados por coma (default: {DEFAULT_SCAN})")
    parser.add_argument("--timeout", type=float, default=0.6,
                        help="timeout por puerto al escanear (default: 0.6)")
    parser.add_argument("--concurrency", type=int, default=256,
                        help="conexiones simultáneas al escanear (default: 256)")
    parser.add_argument("--no-mdns", action="store_true",
                        help="no usar adb mdns services")
    parser.add_argument("--no-scan", action="store_true",
                        help="no escanear puertos")
    parser.add_argument("--watch", action="store_true",
                        help="reconectar indefinidamente si se cae")
    parser.add_argument("--interval", type=float, default=5.0,
                        help="segundos entre comprobaciones con --watch")
    args = parser.parse_args()

    if not shutil.which(ADB):
        sys.exit(f"no encuentro {ADB!r} en PATH")
    if not args.ip:
        sys.exit("indica la IP del teléfono o define ADB_WIFI_IP")
    if args.pair_code and not re.fullmatch(r"\d{6}", args.pair_code):
        sys.exit("el código de emparejamiento debe tener 6 dígitos")

    run(["start-server"], timeout=15)

    if args.pair_code:
        ports = discover(args.ip, args, force_scan=True)
        if not ports:
            sys.exit("no hay puertos abiertos; activa Wireless debugging y abre 'Pair device with pairing code'")
        if not pair(args.ip, ports, args.pair_code):
            sys.exit("no se pudo emparejar; revisa el código y que la pantalla de pairing siga abierta")
        time.sleep(1)

    serial = find(args.ip, args)
    if not serial:
        sys.exit(
            "sin conexión. Activa Wireless debugging, usa la misma red y, si es la primera vez, "
            "pasa --pair-code con el código que muestra el teléfono"
        )

    print(serial)
    if not args.watch:
        return

    backoff = 2.0
    try:
        while True:
            if state_of(serial) == "device":
                time.sleep(args.interval)
                continue
            print(f"Conexión perdida con {serial}; reconectando...")
            serial = find(args.ip, args, quiet=True)
            if serial:
                print(serial)
                backoff = 2.0
                time.sleep(args.interval)
                continue
            time.sleep(backoff)
            backoff = min(backoff * 2, 30.0)
    except KeyboardInterrupt:
        print("Detenido")

if __name__ == "__main__":
    main()
