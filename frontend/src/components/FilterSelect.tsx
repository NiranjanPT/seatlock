import { useId } from 'react';

/** A labelled filter `<select>` with an "All …" option first (value `''`). */
export function FilterSelect({
  label,
  allLabel,
  value,
  options = [],
  onChange,
}: {
  label: string;
  allLabel: string;
  value: string;
  options?: string[];
  onChange: (value: string) => void;
}) {
  const id = useId();
  // A shared link may carry a value in another case ("pune"), or one that no longer exists: show it anyway, so the
  // select never claims "All" while the list is filtered
  const match = options.find((option) => option.toLowerCase() === value.toLowerCase());
  const choices = value && !match ? [value, ...options] : options;
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-sm font-medium text-slate-700">
        {label}
      </label>
      <select
        id={id}
        value={match ?? value}
        onChange={(event) => onChange(event.target.value)}
        className="focus:border-brand-600 rounded-md border border-slate-300 bg-white px-3 py-2 text-sm"
      >
        <option value="">{allLabel}</option>
        {choices.map((option) => (
          <option key={option} value={option}>
            {option}
          </option>
        ))}
      </select>
    </div>
  );
}
