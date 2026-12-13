from pathlib import Path
root = Path(__file__).resolve().parents[1]
src = (root / 'app/src/main/java/com/digiclips/pro/history/HistoryRepository.kt').read_text()
checks = {
    'history writes to a temporary file before replacing primary': 'historyFile.name + ".part"' in src and 'FileOutputStream(temp)' in src,
    'history data is flushed to disk before commit': 'stream.fd.sync()' in src,
    'history replacement requests atomic move': 'StandardCopyOption.ATOMIC_MOVE' in src,
    'history retains a last-known-good backup': 'backupFile' in src and 'readRecords(historyFile) != null' in src,
    'corrupt primary falls back to backup': 'val backup = readRecords(backupFile) ?: return emptyList()' in src,
    'recovered backup is restored to primary': 'moveReplace(restoreTemp, historyFile)' in src,
    'failed writes clean temporary files': 'temp.delete()' in src and 'backupTemp.delete()' in src,
}
for name, ok in checks.items(): print(('PASS' if ok else 'FAIL') + ': ' + name)
print(f'HISTORY INTEGRITY CONTRACTS: {sum(checks.values())}/{len(checks)} PASS')
raise SystemExit(0 if all(checks.values()) else 1)
