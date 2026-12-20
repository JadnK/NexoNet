import { useMemo, useState } from "react";
import type { Task } from "../api";
import { Tabs } from "../ui";

/** The main network (tasks without category) and "everything". Category names cannot start with @. */
export const NETWORK = "@network";
export const ALL = "@all";
const STORAGE_KEY = "nexonet-category";

function stored(): string {
  try {
    return localStorage.getItem(STORAGE_KEY) ?? NETWORK;
  } catch {
    return NETWORK;
  }
}

/**
 * Which category Übersicht, Services and Tasks show. The choice is shared between those pages and kept per
 * browser. Without any category the bar is hidden and everything is shown.
 */
export function useCategory(tasks: Task[] | null | undefined) {
  const [chosen, setChosen] = useState(stored);
  const list = tasks ?? [];
  const categories = useMemo(
    () => [...new Set(list.map((t) => t.category ?? "").filter(Boolean))].sort((a, b) => a.localeCompare(b, "de")),
    [list],
  );
  const hasNetwork = list.some((t) => !t.category);
  const byTask = useMemo(() => new Map(list.map((t) => [t.name, t.category ?? ""])), [list]);

  let value = chosen;
  if (categories.length === 0) value = ALL;
  else if (value === NETWORK && !hasNetwork) value = categories[0];
  else if (value !== NETWORK && value !== ALL && !categories.includes(value)) value = hasNetwork ? NETWORK : categories[0];

  const set = (next: string) => {
    setChosen(next);
    try {
      localStorage.setItem(STORAGE_KEY, next);
    } catch {
      // private mode: the choice just isn't kept
    }
  };

  /** True when a task (by name) belongs to the chosen category. Unknown tasks show until tasks are loaded. */
  const matches = (task: string) => {
    if (value === ALL || !tasks) return true;
    const category = byTask.get(task);
    if (category === undefined) return value === NETWORK;
    return value === NETWORK ? category === "" : category === value;
  };

  // only worth a bar when there are at least two groups to switch between
  const groups = categories.length + (hasNetwork ? 1 : 0);
  return { value, set, categories, hasNetwork, matches, visible: groups > 1 };
}

export function CategoryTabs({ category }: { category: ReturnType<typeof useCategory> }) {
  if (!category.visible) return null;
  return (
    <Tabs
      value={category.value}
      onChange={category.set}
      tabs={[
        { id: NETWORK, label: "Netzwerk", hidden: !category.hasNetwork },
        ...category.categories.map((c) => ({ id: c, label: c })),
        { id: ALL, label: "Alle" },
      ]}
    />
  );
}
