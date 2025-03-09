import { useEffect, useRef, useState } from "react";
import { api, type Job } from "../api";
import { useLiveEvents } from "../live";
import { relTime } from "../format";
import { Bar, Lamp, useFeedback } from "../ui";

/** Background jobs (downloads, installs) in the top bar with a small popover. */
export default function Jobs() {
  const [jobs, setJobs] = useState<Record<string, Job>>({});
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const { toast } = useFeedback();

  useEffect(() => {
    api.get<Job[]>("/api/jobs").then((list) => setJobs(Object.fromEntries(list.map((j) => [j.id, j])))).catch(() => undefined);
  }, []);

  useLiveEvents("jobs", (data) => {
    const job = data as Job;
    setJobs((current) => {
      const previous = current[job.id];
      if (previous?.state === "RUNNING" && job.state !== "RUNNING") {
        toast(job.state === "DONE" ? `${job.title}: fertig` : `${job.title}: ${job.message}`, job.state === "FAILED");
      }
      return { ...current, [job.id]: job };
    });
  });

  useEffect(() => {
    const close = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);

  const list = Object.values(jobs).sort((a, b) => b.createdAt - a.createdAt).slice(0, 12);
  const running = list.filter((j) => j.state === "RUNNING").length;
  if (list.length === 0) return null;

  return (
    <div ref={ref} style={{ position: "relative" }}>
      <button className="btn ghost small" onClick={() => setOpen(!open)} aria-expanded={open}>
        <Lamp color={running ? "yellow" : "off"} blink={running > 0} />
        {running ? `${running} Auftrag läuft` : "Aufträge"}
      </button>
      {open && (
        <div className="jobs-pop">
          {list.map((job) => (
            <div className="job" key={job.id}>
              <div className="row">
                <Lamp color={job.state === "RUNNING" ? "yellow" : job.state === "DONE" ? "green" : "red"} blink={job.state === "RUNNING"} />
                <strong style={{ flex: 1 }}>{job.title}</strong>
                <span className="faint small">{relTime(job.createdAt)}</span>
              </div>
              {job.state === "RUNNING" && job.progress >= 0 && (
                <div style={{ marginTop: 6 }}>
                  <Bar value={job.progress} max={1} />
                </div>
              )}
              <div className="muted small" style={{ marginTop: 4 }}>
                {job.message}
              </div>
              {job.log.length > 0 && <pre className="small">{job.log.slice(-4).join("\n")}</pre>}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
