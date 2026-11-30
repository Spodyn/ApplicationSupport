/** The hexagon product mark. Decorative; callers provide the accessible name. */
export function BrandMark({ size = "default", className }: { size?: "default" | "sm"; className?: string }) {
  return (
    <span aria-hidden="true" data-size={size} className={className ? `usi-logo ${className}` : "usi-logo"}>
      <i /><i /><i />
    </span>
  )
}
