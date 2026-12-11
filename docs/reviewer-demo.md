# Reviewer demo setup

Reviewers can sign in, add a Playlist (M3U) source, and play a public domain stream without any demo content built into the app. The owner provisions the demo server, account, and test playlist links outside the repo. Reviewers receive those details through Play reviewer notes at review time.

The app contains no demo provider, channel, or stream of its own. Credentials reviewers enter go only to the hosts they enter. The app stores direct source credentials only on the device, encrypted, and sends them only to the host configured for that source.

## Play Console App Access note (paste-ready)

Paste this into Play Console → App access:

```text
BeaconOps does not operate Grainwave user accounts and holds no user account data. Grainwave is a client that connects to self-hosted Silo servers: users sign in to a server they run or are allowed to use, and sign-in tokens stay on the device and go only to that server. The demo server and account provided for Play review are solely so reviewers can sign in and use the client. They are not a BeaconOps-operated Grainwave account service, and no production Grainwave account is required to use the app.
```

## OWNER-ACTION items

### OWNER-ACTION 1: Provision a demo Silo server and account

Provision a demo Silo server that Play reviewers can reach over the network. Create a demo account on that server for reviewer sign in. Put the server address and demo sign in details in Play reviewer notes. Do not commit them to this repo.

Confirm the demo account can sign in on phone and TV and can open Live TV.

### OWNER-ACTION 2: Supply one public domain live test playlist and guide

Supply one public domain live test Playlist (M3U) URL and one matching EPG URL for reviewers to enter at review time. Put both links in Play reviewer notes. Never commit them to this repo, to docs, or to sample data.

Pick a playlist that returns live channels quickly and an EPG file that matches channel IDs in that playlist. Test both links before you submit for review.

### OWNER-ACTION 3: Optionally run a demo gateway for DVR and Sports review

Optionally run a demo gateway for the DVR and Sports review. Point the demo Silo account at that gateway so reviewers can open recordings and the Sports hub. Skip this item if you only want reviewers to check direct Playlist (M3U) sources. Direct sources do not use the gateway for guide sync, Sports, or DVR.

## Flow for reviewers: add a source on one device

1. Sign in to Silo with the demo account through normal sign in.
2. Open Live TV.
3. Choose to add a source. On phone the screen title is Add Live TV Source. On TV the screen title is Add Live TV source.
4. Choose Playlist (M3U).
5. On phone, keep From URL selected. Enter a source name in Source name. Paste the test playlist link into the Playlist URL field. Paste the test EPG link into the Guide URL (optional) field under Guide (XMLTV, optional). On TV, enter a source label, paste the playlist link into Playlist (M3U) URL, and paste the EPG link into Guide (XMLTV) URL (optional) if you have one.
6. Choose Check playlist. The app shows Checking playlist on phone and Checking Playlist (M3U) on TV while it runs the preflight check. Fix any error the screen reports, then choose Check playlist again.
7. On the Choose channel groups step, keep Select all or pick the groups you want. Choose Continue on phone.
8. Leave Hide adult groups on, or turn it off. On phone, turn on Hide adult groups only if you also set the 4 digit PIN it asks for. Choose Import source.
9. Wait for Importing channels to finish. Phone shows Source ready. TV shows Source added. Choose Done.
10. Open the guide, pick a channel from the imported source, and play it. Play one public domain stream to confirm playback works. If the EPG link matched, guide data shows for matched channels.

## Flow for reviewers: send the source from phone to TV

Use this flow when reviewers have both a phone and a TV on the same network.

1. On the TV, open Live TV and choose Add Live TV source.
2. Choose Add from your phone. Leave this screen open. It shows the TV address, the Pairing code, and how long until the code expires.
3. On the phone, sign in to Silo with the demo account if you have not already. Add the Playlist (M3U) source on the phone first by following the flow above, or open Send source to TV from source management for a playlist URL source.
4. On the phone Send source to TV screen, enter the TV IP address, the Port, and the exact 10 character pairing code from the TV screen. Use manual code entry. Type each value from the TV screen.
5. Choose Send to TV. Wait for Sent to TV on the phone.
6. On the TV, review the Confirm source from phone screen. Check the source name and host shown. Choose Accept to add the source, or Reject to cancel.
7. Wait for the import to finish. TV shows Source added. Choose Done, open the guide, and play a channel to confirm it works.

If the code expires or shows too many attempts, choose New pairing code on the TV, then repeat the phone entry steps with the new details.

## What reviewers should not expect

The app ships no channels, playlists, or streams. Reviewers only see channels from the demo Silo and gateway account they sign in to, plus the direct source they add from the links in reviewer notes. Deleting that direct source on the device deletes its stored credentials from that device.
