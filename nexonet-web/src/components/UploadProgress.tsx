import { bytes } from "../format";

export interface Progress {
  /** What is happening, e.g. "world wird hochgeladen". */
  label: string;
  loaded: number;
  total: number;
  /** Optional: files done / all files, for folder uploads. */
  files?: [number, number];
  /** The server is unpacking or saving after the bytes arrived. */
  finishing?: boolean;
}

/** Progress bar shown while files go up – so it is clear the upload is still running. */
export default function UploadProgress({ progress }: { progress: Progress | null }) {
  if (!progress) return null;
  const percent = progress.total > 0 ? Math.min(100, Math.round((progress.loaded / progress.total) * 100)) : 0;
  const busy = progress.finishing || progress.total === 0;
  return (
    <div className="upload-progress" role="status" aria-live="polite">
      <div className="upload-progress-text">
        <span>{progress.label}</span>
        <span className="mono">
          {busy && progress.total === 0
            ? "wird vorbereitet …"
            : progress.finishing
              ? "Server speichert …"
              : `${percent} % · ${bytes(progress.loaded)} von ${bytes(progress.total)}`}
          {progress.files ? ` · ${progress.files[0]}/${progress.files[1]} Dateien` : ""}
        </span>
      </div>
      <div className={`upload-progress-bar${busy ? " busy" : ""}`}>
        <span style={{ width: busy ? undefined : `${percent}%` }} />
      </div>
    </div>
  );
}
