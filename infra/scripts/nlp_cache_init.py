"""Isolated pinned-model cache preparation. No model imports or loading."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys

SOURCE_MANIFEST = Path(__file__).with_name("nlp_source_manifest.json")

def source_integrity():
    # Lazy loading keeps standalone cache initialization/check independent.
    from importlib.util import spec_from_file_location, module_from_spec
    spec = spec_from_file_location("infra_nlp_source_integrity",
                                   Path(__file__).with_name("nlp_source_integrity.py"))
    module = module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

MODELS = (
    {
        "repo": "dragonkue/multilingual-e5-small-ko-v2",
        "revision": "fcfc26bf355882620c48df58be112275bd756f50",
        "files": ("1_Pooling/config.json", "config.json", "config_sentence_transformers.json",
                  "model.safetensors", "modules.json", "sentence_bert_config.json",
                  "special_tokens_map.json", "tokenizer.json", "tokenizer_config.json"),
    },
    {
        "repo": "cross-encoder/mmarco-mMiniLMv2-L12-H384-v1",
        "revision": "1427fd652930e4ba29e8149678df786c240d8825",
        "files": ("config.json", "model.safetensors", "sentencepiece.bpe.model",
                  "special_tokens_map.json", "tokenizer.json", "tokenizer_config.json"),
    },
)
ENVIRONMENT = {
    "EMBEDDING_MODEL": MODELS[0]["repo"],
    "EMBEDDING_REVISION": MODELS[0]["revision"],
    "EMBEDDING_PREFIX": "query: ",
    "ANSWER_RERANKER": MODELS[1]["repo"],
    "ANSWER_RERANKER_REVISION": MODELS[1]["revision"],
}
MARKER = "ax-nlp-cache-complete.json"


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def snapshot(root, model):
    return root / "hub" / ("models--" + model["repo"].replace("/", "--")) / "snapshots" / model["revision"]


def file_records(root):
    records = []
    for model in MODELS:
        folder = snapshot(root, model)
        for name in model["files"]:
            path = folder / name
            if not path.is_file() or path.stat().st_size == 0:
                raise ValueError("Required cache file is missing or empty")
            # HF snapshot symlinks must stay within this new cache's hub directory.
            if not path.resolve().is_relative_to((root / "hub").resolve()):
                raise ValueError("Cache file escapes its dedicated hub directory")
            records.append({"path": path.relative_to(root).as_posix(),
                            "bytes": path.stat().st_size, "sha256": digest(path)})
    return records


def initialize(root, downloader=None):
    root = root.resolve()
    if not root.is_dir() or any(root.iterdir()):
        raise ValueError("Initialization requires an existing EMPTY new directory; nothing was removed")
    if os.environ.get("HF_HUB_OFFLINE") != "0":
        raise ValueError("Only the dedicated initialization process may set HF_HUB_OFFLINE=0")
    # Atomic claim also rejects concurrent initialization. Retain on failure.
    (root / ".ax-nlp-cache-init-lock").mkdir(mode=0o700)
    if downloader is None:
        from huggingface_hub import snapshot_download
        downloader = snapshot_download
    for model in MODELS:
        downloader(repo_id=model["repo"], revision=model["revision"],
                   cache_dir=str(root / "hub"), allow_patterns=list(model["files"]),
                   max_workers=1, token=False)
    manifest = {"schema": 1, "models": json.loads(json.dumps(list(MODELS))),
                "files": file_records(root)}
    with (root / MARKER).open("x", encoding="utf-8") as stream:
        json.dump(manifest, stream, indent=2)
    return manifest


def verify_cache(root):
    root = root.resolve()
    manifest = json.loads((root / MARKER).read_text(encoding="utf-8"))
    expected = json.loads(json.dumps(list(MODELS)))
    if manifest.get("schema") != 1 or manifest.get("models") != expected:
        raise ValueError("Cache model/revision manifest mismatch")
    if manifest.get("files") != file_records(root):
        raise ValueError("Cache file integrity mismatch")
    return manifest


def verify_runtime(source_dir=Path("/srv"), manifest_path=SOURCE_MANIFEST):
    source_integrity().verify_source(source_dir, manifest_path)
    for key, value in ENVIRONMENT.items():
        if os.environ.get(key) != value:
            raise ValueError("Pinned NLP model environment mismatch: " + key)
    if os.environ.get("HF_HOME") != "/models" or os.environ.get("HF_HUB_OFFLINE") != "1":
        raise ValueError("Normal NLP execution requires HF_HOME=/models and offline mode")
    if not os.environ.get("NLP_SERVICE_TOKEN"):
        raise ValueError("NLP_SERVICE_TOKEN must not be empty")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("initialize", "check", "serve"))
    parser.add_argument("--cache-root", type=Path, default=Path("/models"))
    args = parser.parse_args()
    try:
        if args.mode == "initialize":
            initialize(args.cache_root)
            print("Pinned model cache initialized; no model was loaded.")
        else:
            if args.mode == "serve":
                verify_runtime()
            verify_cache(args.cache_root)
            if args.mode == "serve":
                os.execvp("uvicorn", ["uvicorn", "app.main:create_app", "--factory",
                                     "--host", "0.0.0.0", "--port", "8000"])
            print("Pinned model cache integrity verified; no model was loaded.")
    except Exception:
        # Dependency errors may contain authenticated URLs; do not echo exceptions.
        print("NLP cache/preflight failed. Check source pins, environment, permissions, "
              "disk space and a NEW empty initialization directory. No cleanup was performed.",
              file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
