"""Run the standalone runtime contracts against the actual Bridge core JAR."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile
from validation_process import JAVA_LIMITS, JAVAC_LIMITS, run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build', required=True, type=Path)
    parser.add_argument('--java-home', required=True, type=Path)
    parser.add_argument('--junit', required=True, type=Path)
    parser.add_argument('--hamcrest', required=True, type=Path)
    parser.add_argument('--gson', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    args.output.mkdir(parents=True, exist_ok=False)
    result = {'status': 'running', 'original_runtime_classes_on_classpath': False,
              'fresh_test_compilation': True, 'modules': []}
    quote = lambda value: '"' + str(value).replace('\\', '/') + '"'
    try:
        build = json.loads((args.build / 'build.json').read_text(encoding='utf-8'))
        core = next(Path(p).resolve(strict=True) for p in build['artifacts'] if 'com.codepilot1c.core_' in p)
        result.update(core=str(core), core_sha256=hashlib.sha256(core.read_bytes()).hexdigest())
        with zipfile.ZipFile(core) as jar:
            if 'com/codepilot1c/runtime/agent/AgentRuntime.class' not in jar.namelist():
                raise ValueError('The packaged core has no worker runtime')
        dependencies = [core, args.junit, args.hamcrest, args.gson]
        dependency_classpath = os.pathsep.join(str(path.resolve(strict=True)) for path in dependencies)
        for name in ['kernel', 'config', 'provider', 'mcp-client', 'agent']:
            module = root / 'runtime' / ('codepilot-runtime-' + name)
            test_root = module / 'src/test/java'
            sources = sorted(test_root.rglob('*.java'))
            tests = [source.relative_to(test_root).with_suffix('').as_posix().replace('/', '.')
                     for source in sources if source.name.endswith('Test.java')]
            if not tests:
                raise ValueError('No source runtime tests found in ' + name)
            source_hashes = {str(source): hashlib.sha256(source.read_bytes()).hexdigest()
                             for source in sources}
            test_classes = args.output / (name + '-test-classes')
            test_classes.mkdir()
            runner_source = root / 'tools/RuntimeArtifactTestRunner.java'
            source_hashes[str(runner_source)] = hashlib.sha256(runner_source.read_bytes()).hexdigest()
            compile_arguments = ['--release', '17', '-encoding', 'UTF-8',
                                 '-classpath', dependency_classpath, '-d', str(test_classes.resolve()),
                                 str(runner_source), *[str(source) for source in sources]]
            compile_argfile = args.output / (name + '-javac.args')
            compile_argfile.write_text('\n'.join(quote(value) for value in compile_arguments) + '\n',
                                       encoding='utf-8')
            compile_log = args.output / (name + '-javac.log')
            with compile_log.open('wb') as stream:
                compiled = run([str(args.java_home / 'bin/javac.exe'), *JAVAC_LIMITS,
                                           '@' + str(compile_argfile.resolve())], stdout=stream,
                                          stderr=subprocess.STDOUT, check=False,
                                          receipt=args.output / (name + '-compile-resources.json'))
            if compiled.returncode:
                raise RuntimeError('Packaged runtime test compilation failed in ' + name)
            classpath = os.pathsep.join([str(test_classes.resolve()), dependency_classpath])
            junit_report = args.output / (name + '-junit.json')
            arguments = ['-Dfile.encoding=UTF-8', '-Druntime.module.basedir=' + str(module),
                         '-Druntime.kernel.basedir=' + str(module),
                         '-classpath', classpath, 'RuntimeArtifactTestRunner',
                         str(junit_report.resolve()), *tests]
            argfile = args.output / (name + '.args')
            argfile.write_text('\n'.join(quote(value) for value in arguments) + '\n', encoding='utf-8')
            log = args.output / (name + '.log')
            with log.open('wb') as stream:
                completed = run([str(args.java_home / 'bin/java.exe'), *JAVA_LIMITS, '@' + str(argfile.resolve())],
                                args.output / (name + '-test-resources.json'),
                                stdout=stream, stderr=subprocess.STDOUT, check=False)
            junit_result = json.loads(junit_report.read_text(encoding='utf-8'))
            unchanged = all(hashlib.sha256(Path(source).read_bytes()).hexdigest() == digest
                            for source, digest in source_hashes.items())
            passed = completed.returncode == 0 and junit_result['tests_passed'] > 0 and unchanged
            result['modules'].append({'module': name, 'status': 'passed' if passed else 'failed',
                                      'tests_passed': junit_result['tests_passed'],
                                      'tests_skipped': junit_result['tests_skipped'],
                                      'tests_failed': junit_result['tests_failed'],
                                      'junit_report': str(junit_report), 'exit_code': completed.returncode,
                                      'classes': tests, 'log': str(log), 'compile_log': str(compile_log),
                                      'source_hashes': source_hashes, 'sources_unchanged': unchanged})
            if not passed:
                raise RuntimeError('Packaged runtime contract failure in ' + name)
        if hashlib.sha256(core.read_bytes()).hexdigest() != result['core_sha256']:
            raise RuntimeError('Packaged core changed during verification')
        result['status'] = 'passed'
        result['tests_passed'] = sum(module['tests_passed'] for module in result['modules'])
        result['tests_skipped'] = sum(module['tests_skipped'] for module in result['modules'])
    except Exception as failure:
        result.update(status='failed', error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        (args.output / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'status': result['status'], 'tests_passed': result['tests_passed'],
                      'core_sha256': result['core_sha256'], 'output': str(args.output)}, indent=2))


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
