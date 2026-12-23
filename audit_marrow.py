"""Read-only check of the pinned Marrow inventory against an unpacked, clean source tree."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from hashlib import sha256
from pathlib import Path
import re
import sys

PIN = 'de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd'
TREE = 'efa61dc7be8578241d321345a0a9bfbada056d5462e21f3397f2c8572f147abb'
HERE = Path(__file__).resolve().parent


def inventory(root):
    result = defaultdict(dict)

    def scan(family, path, pattern, prefix=''):
        data = (root / path).read_text()
        for m in re.finditer(pattern, data, re.M):
            key = prefix + m.group(1)
            result[family].setdefault(key, f"{path}:{data.count(chr(10), 0, m.start())+1}")

    def enum(family, path, name):
        data = (root / path).read_text()
        start = data.index('enum ' + name + ' {')
        for m in re.finditer(r'^    (\w+)\b', data[start:data.index('\n}', start)], re.M):
            result[family][m[1]] = f"{path}:{data.count(chr(10), 0, start+m.start())+1}"

    main = (root / 'cli/main.blood').read_text()
    registered = re.findall(r'"([\w-]+)"', main.split('fn registered_cli_subcommands()')[1].split('\n}')[0])
    handlers = dict(re.findall(r'cmd == "([\w-]+)" \{\s*return (cmd_\w+)\(', main))
    if sorted(registered) != sorted(handlers):
        raise ValueError('CLI registry differs from dispatch')
    for f in sorted((root / 'cli').glob('*.blood')):
        for i, line in enumerate(f.read_text().splitlines(), 1):
            m = re.match(r'^(?:pub |priv )?fn (cmd_\w+)\(', line)
            if m and m[1] in handlers.values():
                name = next(k for k, v in handlers.items() if v == m[1])
                result['CLI'][name] = f'{f.relative_to(root)}:{i}'
    if set(registered) != result['CLI'].keys():
        raise ValueError('Unresolved command implementation')
    scan('Global', 'cli/main.blood', r'cmd == "(-[^"]+|help|version)"')
    driver = 'cli/cmd_drive_mcp_dev_install.blood'
    scan('Drive', driver, r'\bverb == "(\w+)"')
    scan('Shorthand', driver, r'\bfirst == "(\w+)"')
    scan('MCP', driver, r'\\"name\\":\\"(mc_\w+)\\"')
    if set(re.findall(r'tname == "(mc_\w+)"', (root / driver).read_text())) != result['MCP'].keys():
        raise ValueError('MCP listing differs from dispatch')
    router, media, bot = ('packages/agent/'+p+'.blood' for p in ('agent/lib','agent/bot_media','bot/jobs'))
    for method in ('get', 'post'):
        scan('HTTP', router, r'eq_str_bytes\("(/[^"]+)", path\) \{\s*if !is_'+method, method.upper())
    for f in (router, media):
        scan('Act', f, r'\bkind == "(\w+)"')
    for family, name in [('Wait','WaitKind'), ('Clock','ClockMode'), ('AgentAction','AgentAction')]:
        enum(family, router, name)
    enum('WorldAction', media, 'WorldAction')
    enum('Job', bot, 'JobKind')
    enum('JobState', bot, 'JobState')
    scan('Events', bot, r'^pub const EV_(\w+):')
    enum('E2E', 'cli/cmd_e2e.blood', 'E2eStepKind')
    for family, name in [('Record','RecordStepKind'),('Easing','RecordEasing'),('Sweep','RecordSweepMode')]:
        enum(family, 'cli/cmd_record.blood', name)
    for name in ('PaceMode','RecordCodec','RecordState'):
        enum(name, 'packages/agent/video/ring.blood', name)
    scan('Stage', 'packages/agent/video/lib.blood', r'^pub const STAGE_(\w+):')
    scan('Workspace', 'workspace.blood', r'^\s*"([^"]+)"')
    for name in ('lib','services_v2'):
        f = 'packages/sdk/'+name+'.blood'
        data = (root/f).read_text()
        for service in re.finditer(r'^pub (?:shareable )?service (\w+) \{(.*?)^\}', data, re.M|re.S):
            for m in re.finditer(r'^    fn (?:r#)?(\w+)\(', service[2], re.M):
                result[service[1]][m[1]] = f"{f}:{data.count(chr(10), 0, service.start(2)+m.start())+1}"
    scan('Sim', 'packages/sdk/sim_host.blood', r'^pub fn ([\w.]+)\(')
    scan('Opcode', 'packages/sdk/vtable_proxy.blood', r'^pub const OP_(\w+):')
    wire = 'packages/core/wire/lib.blood'
    schema = 'packages/core/wire/abi_schema.blood'
    scan('Hook', wire, r'^pub const HOOK_(\w+): u64 = 1u64 <<')
    scan('Alias', schema, r'^pub const HOOK_(\w+): u64 = 1u64 <<')
    for f in (wire, schema):
        scan('Command', f, r'^pub const CMD_(\w+): u16 = \d+u16')
    scan('Query', wire, r'^pub const QUERY_(\w+): u64')
    scan('Module', wire, r'^pub const BMOD_OP_(\w+):')
    scan('State', router, r'\bkey == "(\w+)"')
    data = (root / router).read_text()
    section = data[data.index('priv fn encode_bench_json'):data.index('priv fn handle_bench_request')]
    for m in re.finditer(r'\\"(\w+)\\":', section):
        line = data.count(chr(10), 0, data.index(section) + m.start()) + 1
        result['Metrics'].setdefault(m[1], f"{router}:{line}")

    def within(family, path, function, pattern):
        src = (root / path).read_text()
        start = src.index('fn ' + function + '(')
        for m in re.finditer(pattern, src[start:src.index('\n}', start)]):
            line = src.count(chr(10), 0, start + m.start()) + 1
            result[family].setdefault(m[1], f"{path}:{line}")

    site = 'cli/cmd_capture_site.blood'
    within('SiteAction', site, 'cs_parse_action', r'\bkind == "(\w+)"')
    within('SiteItem', site, 'cs_parse_plan_raw', r'\bkind == "(\w+)"')
    within('Property', 'cli/cmd_prop.blood', 'prop_suite_name', r'"(\w+)"')
    scan('Recovery', 'cli/cmd_bench_ab.blood', r'a == "(--resume|--cooldown-sec)"')
    for module in ('lib', 'structure', 'sponge', 'litematic'):
        scan('Schematic', f'packages/game/schematic/{module}.blood', r'^pub fn ([\w.]+)\(')
    scan('Pane', 'tests/e2e/capture_plan.json', r'"pane":\s*"(\w+)"')
    for group, path in [
        ('TestTier', 'cli/cmd_test_tiers'), ('MvmapAction', 'cli/cmd_mvmap'),
        ('CaptureKind CaptureRequires', 'cli/cmd_capture'),
        ('BenchAbMode BenchAbArm BenchAbMachine BenchAbMcVersion BenchAbGcMode '
         'BenchAbJavaSlot BenchAbDriver BenchAbCloudMode', 'cli/cmd_bench_ab'),
        ('Gen200DepFormat', 'cli/cmd_bench_tools'),
        ('UpstreamKind PathVerdict', 'packages/agent/importer/policy'),
        ('AssetKind', 'packages/agent/importer/plan'),
    ]:
        for name in group.split():
            enum(name, path+'.blood', name)
    return result


def check(root, locations):
    refs = inventory(root)
    matrix = (HERE / 'MARROW_COVERAGE.md').read_text()
    # Historical comparison IDs stay independent of the current product plan.
    owners = set('M0 M1a M1b M2 M3a M3b M4 M5 M6 M7 B1 B2 T1 T2 I1 W1 P1 P2 A1a A1b C1 D1'.split())
    rows = defaultdict(Counter)
    errors = []
    if PIN not in matrix:
        errors.append('Missing source pin')
    for line in matrix.splitlines():
        if not line.startswith('| ') or line.startswith('| Family |'):
            continue
        family, names, decision, owner, why = (x.strip() for x in line.strip('|').split('|'))
        if not names or not why or decision not in ('Plan','Adapt','Exclude'):
            errors.append('Incomplete decision: '+line)
        if (owner != '—' if decision == 'Exclude' else not owner or set(owner.split()) - owners):
            errors.append('Unknown historical ID: '+line)
        rows[family].update(names.split())
    for family in sorted(refs.keys() | rows.keys()):
        expected = Counter(refs[family].keys())
        found = rows[family]
        if found != expected:
            errors.append(f'{family} missing {dict(expected-found)}, excess {dict(found-expected)}')
        if locations:
            for key, file in refs[family].items():
                print(f'{family}\t{key}\t{file}')
    paths = sorted(p for p in root.rglob('*') if '.git' not in p.relative_to(root).parts and p.is_file())
    digest = sha256()
    for p in paths:
        if p.is_symlink():
            raise ValueError('Refuse symlink: '+str(p))
        digest.update(p.relative_to(root).as_posix().encode()+b'\0'+sha256(p.read_bytes()).digest())
    if digest.hexdigest() != TREE:
        errors.append('Tree differs from clean pin '+PIN+' (including extra files). Review source changes.')
    print(' '.join(f'{k}={len(v)}' for k,v in refs.items()), file=sys.stderr)
    print(f'{len(paths)} files, {sum(map(len, refs.values()))} scoped identifiers', file=sys.stderr)
    if errors:
        raise SystemExit('\n'.join(errors))
    print('Source fingerprint and named coverage matched.', file=sys.stderr)


if __name__ == '__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('--locations', action='store_true')
    args = parser.parse_args()
    check(args.source.resolve(), args.locations)
