import { fireEvent, render } from "@testing-library/react"
import { describe, expect, it } from "vitest"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { centredSquare } from "@/lib/domain/profile"

describe("DEC-USER-PROFILE-001 profile picture", () => {
  it("takes the largest centred square", () => {
    expect(centredSquare(900, 300)).toEqual({ x: 300, y: 0, side: 300 })
    expect(centredSquare(300, 900)).toEqual({ x: 0, y: 300, side: 300 })
  })

  it("shows the picture and falls back to initials when it cannot be loaded", () => {
    const { container } = render(<InitialsAvatar name="Anna Nowak" src="/api/v1/users/1/picture?v=a" />)
    expect(container.textContent).toBe("")
    fireEvent.error(container.querySelector("img")!)
    expect(container.querySelector("img")).toBeNull()
    expect(container.textContent).toBe("AN")
  })
})
