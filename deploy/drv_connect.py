import os, sys
os.chdir('/tmp/xmir-patcher-main')
sys.path.insert(0, '/tmp/xmir-patcher-main')
from gateway import *

pw = open('/tmp/.rpw').read().strip()
gw = create_gateway(timeout=4, die_if_sshOk=True, die_if_ftpOk=True, web_login=pw, try_telnet=True)
hackCheck = gw.detect_hackCheck(update=True)
print('hackCheck =', hackCheck)
ok = False
for mod_name in ['connect6', 'connect5', 'connect7']:
    try:
        import_module(mod_name, gw)
        ok = True
        print('EXPLOIT_OK', mod_name)
        break
    except ExploitFixed as e:
        print('WARN fixed:', mod_name, e)
    except ExploitNotWorked as e:
        print('WARN notworked:', mod_name, e)
if not ok:
    print('ALL_EXPLOITS_FAILED')
