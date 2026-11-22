"""What the LG (webos/build.py) and Samsung (tizen/build.py) packages share: the settings and the web app's files.

The settings come from config.properties, the same file as the Android build. --generic leaves it out (the GitHub
release is built that way): no TMDB key, and the TV's time zone picks the city, the currency and the region.
"""
import json
import os
import re
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, 'tools'))
import translate  # noqa: E402  (the catalogues and the keys the web app uses)

GENERIC = {'tmdbKey': '', 'tmdbRegion': '', 'latitude': '', 'longitude': '', 'city': '', 'language': 'auto',
           'currency': '', 'temperature': 'auto', 'theme': 'auto', 'showCrypto': True, 'hideAnimation': False, 'hideApps': [],
           'shelfApps': [], 'drawerFirst': False}


def config_from_args(args):
    """The settings for these command-line arguments (--generic, --config PATH or config.properties)."""
    if '--generic' in args:
        return dict(GENERIC)
    path = os.path.join(ROOT, 'config.properties')
    if '--config' in args:
        path = os.path.abspath(args[args.index('--config') + 1])
    return read_config(path)


def read_config(path):
    if not os.path.exists(path):
        shutil.copy(os.path.join(ROOT, 'config.example.properties'), path)
        print('Created config.properties: add your TMDB key and your city there (optional), then build again.')
    values = {}
    try:
        with open(path, encoding='utf-8-sig') as f:
            lines = f.readlines()
    except UnicodeDecodeError:   # Notepad's "Unicode" is UTF-16
        sys.exit('config.properties is saved as UTF-16 (Notepad\'s "Unicode"). Save it as UTF-8 and build again.')
    for line in lines:
        line = line.strip()
        if not line or line.startswith('#') or '=' not in line:
            continue
        key, value = line.split('=', 1)
        values[key.strip()] = value.strip().strip('"')

    def number(key, default):
        v = values.get(key, '') or default
        if not re.match(r'^-?\d+(\.\d+)?$', v):
            sys.exit('config.properties: %s must be a number (got "%s")' % (key, v))
        return v

    return {
        'tmdbKey': values.get('tmdb_key', ''),
        'tmdbRegion': values.get('tmdb_region', 'US') or 'US',
        'latitude': number('latitude', '40.7128'),
        'longitude': number('longitude', '-74.0060'),
        'city': values.get('city', ''),
        'language': values.get('language', 'auto') or 'auto',
        'currency': values.get('currency', 'USD') or 'USD',
        'temperature': values.get('temperature', 'auto') or 'auto',
        'theme': values.get('theme', 'auto') or 'auto',
        'showCrypto': values.get('show_crypto', 'true').lower() != 'false',
        'hideAnimation': values.get('hide_animation', 'false').lower() == 'true',
        'hideApps': [s.strip() for s in values.get('hide_apps', '').split(',') if s.strip()],
        'shelfApps': [s.strip() for s in values.get('shelf_apps', '').split(',') if s.strip()],
        'drawerFirst': values.get('drawer_first', 'false').lower() == 'true',
    }


# The coins' logos as SVG paths (BTC, ETH, SOL, USDT), flat and single-color from cryptocurrency-icons (CC0).
COIN_PATHS = [
    ["M 23.189 14.02 c .314 -2.096 -1.283 -3.223 -3.465 -3.975 l .708 -2.84 l -1.728 -.43 l -.69 2.765 c -.454 -.114 -.92 -.22 -1.385 -.326 l .695 -2.783 L 15.596 6 l -.708 2.839 c -.376 -.086 -.746 -.17 -1.104 -.26 l .002 -.009 l -2.384 -.595 l -.46 1.846 s 1.283 .294 1.256 .312 c .7 .175 .826 .638 .805 1.006 l -.806 3.235 c .048 .012 .11 .03 .18 .057 l -.183 -.045 l -1.13 4.532 c -.086 .212 -.303 .531 -.793 .41 c .018 .025 -1.256 -.313 -1.256 -.313 l -.858 1.978 l 2.25 .561 c .418 .105 .828 .215 1.231 .318 l -.715 2.872 l 1.727 .43 l .708 -2.84 c .472 .127 .93 .245 1.378 .357 l -.706 2.828 l 1.728 .43 l .715 -2.866 c 2.948 .558 5.164 .333 6.097 -2.333 c .752 -2.146 -.037 -3.385 -1.588 -4.192 c 1.13 -.26 1.98 -1.003 2.207 -2.538 z m -3.95 5.538 c -.533 2.147 -4.148 .986 -5.32 .695 l .95 -3.805 c 1.172 .293 4.929 .872 4.37 3.11 z m .535 -5.569 c -.487 1.953 -3.495 .96 -4.47 .717 l .86 -3.45 c .975 .243 4.118 .696 3.61 2.733 z"],
    ["M 23.994 16.219 L 16.498 4 L 9 16.22 l 7.498 4.353 l 7.496 -4.354 z M 24 17.616 l -7.502 4.351 L 9 17.617 l 7.498 10.378 L 24 17.616 z"],
    ["M 24.706 19.517 H 10.34 a .59 .59 0 0 0 -.415 .17 l -2.838 2.815 a .291 .291 0 0 0 .207 .498 H 21.66 a .59 .59 0 0 0 .415 -.17 l 2.838 -2.816 a .291 .291 0 0 0 -.207 -.497 z m -3.046 -5.292 H 7.294 l -.068 .007 a .291 .291 0 0 0 -.14 .49 l 2.84 2.816 l .07 .06 c .1 .07 .22 .11 .344 .11 h 14.366 l .068 -.007 a .291 .291 0 0 0 .14 -.49 l -2.84 -2.816 l -.07 -.06 a .59 .59 0 0 0 -.344 -.11 z M 24.706 9 H 10.34 a .59 .59 0 0 0 -.415 .17 l -2.838 2.816 a .291 .291 0 0 0 .207 .497 H 21.66 a .59 .59 0 0 0 .415 -.17 l 2.838 -2.815 A .291 .291 0 0 0 24.706 9 z"],
    ["M 17.922 13.793 v -2.366 h 5.414 V 7.819 H 8.595 v 3.608 h 5.414 v 2.365 c -4.4 .202 -7.709 1.074 -7.709 2.118 c 0 1.044 3.309 1.915 7.709 2.118 v 7.582 h 3.913 v -7.584 c 4.393 -.202 7.694 -1.073 7.694 -2.116 c 0 -1.043 -3.301 -1.914 -7.694 -2.117 z m 0 3.59 v -.002 c -.11 .008 -.677 .042 -1.942 .042 c -1.01 0 -1.721 -.03 -1.971 -.042 v .003 c -3.888 -.171 -6.79 -.848 -6.79 -1.658 c 0 -.809 2.902 -1.486 6.79 -1.66 v 2.644 c .254 .018 .982 .061 1.988 .061 c 1.207 0 1.812 -.05 1.925 -.06 v -2.643 c 3.88 .173 6.775 .85 6.775 1.658 c 0 .81 -2.895 1.485 -6.775 1.657 z"]
]


def coins():
    """The coins' logos as SVG paths (BTC, ETH, SOL, USDT)."""
    out = []
    for name in ('btc', 'eth', 'sol', 'usdt'):
        xml_path = os.path.join(ROOT, 'app', 'res', 'drawable', 'coin_%s.xml' % name)
        if os.path.isfile(xml_path):
            with open(xml_path, encoding='utf-8') as f:
                out.append(re.findall(r'android:pathData="([^"]+)"', f.read()))
    if len(out) == 4:
        return out
    return COIN_PATHS


def catalogues():
    """Each language's catalogue (app/assets/i18n), with only the keys the web app uses: {lang: {key: text}}."""
    keys = translate.web_keys()
    return {lang: {k: v for k, v in sorted(translate.load(lang).items()) if k in keys} for lang in translate.languages()}


def files(config, made_by):
    """The web app's files, {path inside the app: bytes}: web/, the settings, the catalogues, the app's symbols and font."""
    out = {}
    web = os.path.join(ROOT, 'web')
    for name in sorted(os.listdir(web)):
        if os.path.isdir(os.path.join(web, name)):
            continue
        with open(os.path.join(web, name), 'rb') as f:
            out[name] = f.read()
    icons = os.path.join(web, 'icons')
    for name in sorted(os.listdir(icons)):
        with open(os.path.join(icons, name), 'rb') as f:
            out['icons/' + name] = f.read()
    out['config.js'] = ('/* Generated by %s. */\nwindow.CONFIG = %s;\n'
                        % (made_by, json.dumps(config, ensure_ascii=False))).encode('utf-8')
    out['coins.js'] = ('window.COINS = %s;\n' % json.dumps(coins())).encode('utf-8')
    out['i18n.js'] = ('/* Generated by %s from app/assets/i18n. */\nwindow.I18N_CATALOGUES = %s;\n'
                      % (made_by, json.dumps(catalogues(), ensure_ascii=False, separators=(',', ':')))).encode('utf-8')
    symbols = os.path.join(ROOT, 'app', 'assets', 'symbols')
    for name in sorted(os.listdir(symbols)):
        if name.endswith('.png') or name.startswith('LICENSE'):
            with open(os.path.join(symbols, name), 'rb') as f:
                out['symbols/' + name] = f.read()
    for name in ('InterVariable.ttf', 'OFL.txt'):
        with open(os.path.join(ROOT, 'app', 'assets', 'fonts', name), 'rb') as f:
            out['fonts/' + name] = f.read()
    wallpaper = os.path.join(ROOT, 'app', 'assets', 'wallpaper.jpg')
    if os.path.isfile(wallpaper):
        with open(wallpaper, 'rb') as f:
            out['wallpaper.jpg'] = f.read()
    return out


def preview(app, out_dir):
    """Leaves the app's files in out_dir, to open index.html in a browser."""
    if os.path.isdir(out_dir):
        shutil.rmtree(out_dir)
    for path, content in app.items():
        target = os.path.join(out_dir, path)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, 'wb') as f:
            f.write(content)
