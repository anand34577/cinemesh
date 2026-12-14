# Groups and joining

A group is a set of phones that trust each other. Every phone in it can see every other phone's
shared titles and stream from them. A group holds up to 16 phones, and a phone is in one group at a
time.

## Joining

| Method | When to use it |
| --- | --- |
| Scan the QR code in CineMesh (**Friends → Scan QR code**) | Usual way. Fastest, and the most secure: the code carries the host's certificate pin, so the connection is checked from the first byte. |
| Scan with the phone's own camera | Same as above. The camera offers to open CineMesh. |
| Type the six digits | No camera, or scanning fails. The phones find each other with mDNS. |
| Six digits plus an address | The phones can't find each other (some routers block discovery). Tap **Can't find it? Enter an address** and type the address shown under the host's code. |

Whichever way you join, both screens show the same six digits and the host taps **Approve**.
An invite code lasts 5 minutes; the host gets a fresh one automatically.

## Who's here

The Friends tab lists every phone in the group with its battery, how many streams it's serving and
how many titles it shares. A green dot means it's reachable right now. Phones that go out of range
show **Away** and reconnect on their own when they're back; you don't need to rejoin.

## Removing a phone

Tap **Remove** next to a phone, then **Remove from group**. Every phone in the group forgets it, any
stream it was watching stops, and it can only come back with a new invite.

## Leaving

**Leave this group** at the top of the Friends tab. Your folders stop being shared and your resume
positions stay on your phone.

## After a restart

Closing CineMesh or rebooting doesn't take you out of the group. The phones find each other again
when the app opens.
