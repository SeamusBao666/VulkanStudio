"""Exercise the installed Android Git client against a disposable local Git server.

Requires Python cryptography, git, adb and an emulator with the debug and
instrumentation APKs. No external repository, credentials or system CA changes.
"""
import argparse
import base64
import datetime
import http.server
import os
import pathlib
import ssl
import subprocess
import tempfile
import threading
import urllib.parse

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID


def serve(root):
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            url = urllib.parse.urlsplit(self.path)
            if url.path not in ('/synthetic.git/info/refs', '/synthetic.git/git-upload-pack',
                                '/synthetic.git/git-receive-pack'):
                return self.send_error(404)
            auth = self.headers.get('Authorization')
            if 'receive-pack' in self.path and auth != 'Basic ' + base64.b64encode(b'test:synthetic').decode():
                return self.send_error(403)
            length = int(self.headers.get('Content-Length', 0))
            env = dict(os.environ, GIT_PROJECT_ROOT=str(root), GIT_HTTP_EXPORT_ALL='1',
                       PATH_INFO=url.path, REQUEST_METHOD=self.command, QUERY_STRING=url.query,
                       CONTENT_TYPE=self.headers.get('Content-Type', ''), CONTENT_LENGTH=str(length),
                       HTTP_CONTENT_ENCODING=self.headers.get('Content-Encoding', ''),
                       HTTP_GIT_PROTOCOL=self.headers.get('Git-Protocol', ''), REMOTE_USER='test')
            data = subprocess.check_output(['git', 'http-backend'], input=self.rfile.read(length), env=env)
            headers, body = data.split(b'\r\n\r\n', 1)
            self.send_response(200)
            for line in headers.splitlines():
                self.send_header(*line.decode().split(': ', 1))
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        do_POST = do_GET

    server = http.server.ThreadingHTTPServer(('127.0.0.1', 19443), Handler)
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'localhost')])
    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(days=1))
            .not_valid_after(now + datetime.timedelta(days=1))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName('localhost')]), critical=False)
            .sign(key, hashes.SHA256()))
    pem = root / 'server.pem'
    pem.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                      serialization.NoEncryption()) + cert.public_bytes(serialization.Encoding.PEM))
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(pem)
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, base64.b64encode(cert.public_bytes(serialization.Encoding.DER)).decode()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('emulator')
    parser.add_argument('--package', default='dev.vklab.lab', choices=('dev.vklab.lab','dev.vklab.lab.review.dec28'))
    args = parser.parse_args()
    adb = ['adb', '-s', args.emulator]
    if not args.emulator.startswith('emulator-'):
        raise SystemExit('Use a disposable emulator.')
    print(subprocess.check_output(adb + ['emu', 'avd', 'name'], text=True))
    with tempfile.TemporaryDirectory() as temp:
        root = pathlib.Path(temp)
        repo = root / 'synthetic.git'
        subprocess.run(['git', 'init', '--bare', '--initial-branch=main', repo], check=True)
        # Start another branch with an ordinary desktop commit. Include files
        # Studio cannot edit and a non-canonical (but valid) project manifest.
        fixture = {
            'LICENSE': b'fixture\n',
            '.gitignore': b'build/\n',
            'main.cpp': b'int main(){return 0;}\n',
            'src/api.hpp': b'#pragma once\n',
            'project.json': b'{"format":"vkstudio", "version":1, "name":"PC", "mode":"cpp", "folders":["src"]}\n',
        }
        stream = b'commit refs/heads/desktop\ncommitter Test <test@example.invalid> 1730000000 +0000\ndata 4\nDemo\n'
        for path, content in fixture.items():
            stream += f'M 100644 inline {path}\ndata {len(content)}\n'.encode() + content + b'\n'
        subprocess.run(['git', 'fast-import', '--quiet'], cwd=repo, input=stream + b'\ndone\n', check=True)
        server, public = serve(root)
        port = 'tcp:19443'
        subprocess.run(adb + ['reverse', '--no-rebind', port, port], check=True)
        try:
            output = subprocess.check_output(adb + ['shell', 'am', 'instrument', '-w', '-e', 'exercise',
                'git', '-e', 'localCert', public, args.package + '.test/dev.vklab.lab.StudioAiChecks'],
                timeout=120, encoding='utf-8')
            print(output)
            if 'git=PASS' not in output:
                raise SystemExit(1)
            subprocess.run(['git', 'fsck', '--strict'], cwd=repo, check=True)
            assert subprocess.check_output(['git', 'show', 'main:extra.hpp'], cwd=repo) == b'// desktop edit\n'
            assert len(subprocess.check_output(['git', 'show', 'main~3:\u6a21\u578b/mesh.bin'], cwd=repo)) == 32768
            fixture['main.cpp'] = b'int main(){return 7;}\n'
            for path, expected in fixture.items():
                assert subprocess.check_output(['git', 'show', 'desktop:' + path], cwd=repo) == expected, path
        finally:
            server.shutdown()
            server.server_close()
            subprocess.run(adb + ['reverse', '--remove', port], check=True)


if __name__ == '__main__':
    main()
