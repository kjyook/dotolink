# Share tutorial app-icon provenance

The five icons introduced by this work were exported without alteration from PinPop's Figma file
`public-design`, node `Share Tutorial / Local Asset Components` (`1687:2340`), on
2026-09-09. The repository owner supplied that design as the approved local source for the
synthetic DotoLink share tutorial.

The tutorial loads every icon from the repository and never fetches icon artwork at runtime:

- `figma-airdrop.png`: AirDrop-style destination artwork from the local Figma component
- `figma-dm.png`: direct-message paper-plane artwork from the local Figma component
- `figma-instagram.png`: Instagram destination artwork from the local Figma component
- `figma-messages.png`: Messages-style destination artwork from the local Figma component
- `figma-notes.png`: Notes-style destination artwork from the local Figma component

Each Figma export is 512x512 pixels. Its SHA-256 digest is:

- `figma-airdrop.png`: `40a21ac1e68dfea86163bcdd01dda9ac3124766d9a913242d63d90b6b7305368`
- `figma-dm.png`: `7255c74c6e6b89aebff00681835052e93075386b1cc32363daf38f09b9132a52`
- `figma-instagram.png`: `d9284579be8721061dd5700e94b70dc8fd81ee3db5271bd0a16d64453b093596`
- `figma-messages.png`: `33f358e71242d1ef85002c099a67680c15adbe9246e989467af57942d3c4d3fa`
- `figma-notes.png`: `40f6b8a9a6f67002c155173a1995b15f40149608fb0ca858accf7421bc241d1a`

The DotoLink destination imports the owner-supplied app icon from
`assets/branding/app-logo.png`, copied without alteration from the owner’s
`Dotolink/logo/app_logo.png` on 2026-10-01.
The older synthetic app-icon families in this directory remain as inert compatibility assets and
are no longer imported by the share tutorial.
