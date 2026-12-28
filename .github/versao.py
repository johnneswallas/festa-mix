"""Gera versao.json, que o app lê para saber da versão nova sem gastar o limite de consultas da API do GitHub.
Uso: versao.py versao repositorio novidades arquivo..."""
import hashlib, json, os, sys

version, repo, notes, *files = sys.argv[1:]
assets = []
for path in files:
    # O GitHub troca espaços por pontos no nome dos arquivos publicados.
    name = os.path.basename(path).replace(" ", ".")
    with open(path, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    assets.append({"name": name, "digest": "sha256:" + digest,
                   "browser_download_url": f"https://github.com/{repo}/releases/download/v{version}/{name}"})
with open(notes, encoding="utf-8") as f:
    body = f.read()
with open("versao.json", "w", encoding="utf-8") as f:
    json.dump({"tag_name": "v" + version, "body": body, "assets": assets}, f, ensure_ascii=False)
