import { useEffect, useState } from "react";
import { api, enc, type BuildInfo, type VersionInfo } from "../api";
import { Field } from "../ui";

/** Version and build selection for a software type, loaded live from the download APIs. */
export default function VersionPicker({
  software,
  version,
  build,
  onChange,
  lockVersion = false,
  lockBuild = false,
}: {
  software: string;
  version: string;
  build: string;
  /** Shown but not changeable (missing tasks.software / tasks.build). */
  lockVersion?: boolean;
  lockBuild?: boolean;
  onChange: (version: string, build: string, javaMin?: number | null) => void;
}) {
  const [versions, setVersions] = useState<VersionInfo[] | null>(null);
  const [builds, setBuilds] = useState<BuildInfo[]>([]);
  const [showAll, setShowAll] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setVersions(null);
    setError(null);
    api
      .get<VersionInfo[]>(`/api/software/${software}/versions`)
      .then(setVersions)
      .catch((e) => setError(e.message));
  }, [software]);

  useEffect(() => {
    if (!version || software === "CUSTOM") return;
    api
      .get<BuildInfo[]>(`/api/software/${software}/versions/${enc(version)}/builds`)
      .then((list) => setBuilds(list.slice(0, 40)))
      .catch(() => setBuilds([]));
  }, [software, version]);

  const visible = (versions ?? []).filter((v) => showAll || v.stable || v.id === version);
  const selected = versions?.find((v) => v.id === version);

  return (
    <div className="grid-2">
      <Field
        label={software === "CUSTOM" ? "Jar-Datei" : "Version"}
        hint={
          error
            ? `Versionsliste nicht erreichbar: ${error}`
            : selected?.javaMin
              ? `Braucht Java ${selected.javaMin} oder neuer – fehlt es, lädt NexoNet es automatisch.`
              : software === "CUSTOM"
                ? "Eigene Jars lädst du unter Software & Java hoch."
                : undefined
        }
      >
        {versions === null && !error ? (
          <select disabled>
            <option>Lade Versionen …</option>
          </select>
        ) : error ? (
          <input value={version} disabled={lockVersion} onChange={(e) => onChange(e.target.value, build)} />
        ) : (
          <select
            value={version}
            disabled={lockVersion}
            onChange={(e) => {
              const info = versions?.find((v) => v.id === e.target.value);
              onChange(e.target.value, "latest", info?.javaMin);
            }}
          >
            {!versions?.some((v) => v.id === version) && <option value={version}>{version || "Bitte wählen"}</option>}
            {visible.map((v) => (
              <option key={v.id} value={v.id}>
                {v.id}
                {v.stable ? "" : " (Vorabversion)"}
              </option>
            ))}
          </select>
        )}
        {software !== "CUSTOM" && versions && versions.some((v) => !v.stable) && (
          <label className="check small">
            <input type="checkbox" checked={showAll} disabled={lockVersion} onChange={(e) => setShowAll(e.target.checked)} />
            <span>Auch Vorabversionen zeigen</span>
          </label>
        )}
      </Field>
      {software !== "CUSTOM" && (
        <Field label="Build" hint="„Neuester“ prüft bei jedem Start auf Updates (alle 30 Minuten).">
          <select value={build} disabled={lockBuild} onChange={(e) => onChange(version, e.target.value)}>
            <option value="latest">Neuester</option>
            {builds.map((b) => (
              <option key={b.id} value={b.id}>
                {b.id}
                {b.channel && b.channel !== "STABLE" ? ` (${b.channel.toLowerCase()})` : ""}
              </option>
            ))}
          </select>
        </Field>
      )}
    </div>
  );
}
