Files {{version}}: the vault keeps its own thumbnails, and every page starts at the same height.

## Improved

- **The vault opens faster.** Each photo and video in the vault now has a small thumbnail kept inside the vault, encrypted like everything else there. The vault's list no longer has to unlock every whole file to show its picture, and nothing readable is ever written to the phone. Gallery's Hidden uses the same thumbnails.
  - New items get theirs as soon as they go in. Items already in the vault get theirs the first time the list shows them.
  - A thumbnail goes when its item is taken out or deleted, and it isn't part of a locked backup (it is made again after a restore).

## Fixed

- **Pages start at the same height.** Pages you open from another page, such as a folder from Home, now place their content at the same height as Home. Before, they sat a little higher.

## Updating

- Install files-{{version}}.apk over 1.0.8. Nothing is lost, and the vault stays as it is.
- Update Gallery as well to use the shared thumbnails in Hidden. An older Gallery still works as before.
