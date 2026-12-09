# Universal Earbud Controller (UEC)


So, today I happened to think a little too much and ended up trying something I've always wondered about:

**Could I scroll Reels using my headphones?**

Yeah, I know. I'm lazy asf for even thinking about something like this. O_O

But like what if?

Turns out you absolutely can. And even better you can make those little buttons do a lot more.

This repository started because I was bored, didn't have exams, and apparently had nothing better to do than question the purpose of my headphone buttons. O.O

Anyway, here we are.
I'll try to keep exploring and adding more things to this project. There's probably a lot more these little buttons can do than we give them credit for.
The other important details are below, if you feel like taking a look.

# Thanks for stopping by! (●ˇ∀ˇ●)

## What is this?

Universal Earbud Controller is an attempt to make earbud controls more universal by letting you map supported Bluetooth earbud inputs to actions on your Android device (meaning you can trigger different actions on your phone just by pressing your earbud buttons).

The idea is to go beyond the usual play, pause, next and previous controls.

## What can it do?

- Scroll vertically using earbud controls.
- Trigger horizontal swipe gestures.
- Map supported earbud button events to Android interactions.
- Explore more possibilities using Android's accessibility capabilities.

## How does it work?

UEC listens for supported Bluetooth media-button events and translates them into actions using Android's AccessibilityService and gesture dispatch capabilities.

( meaning your Bluetooth sends a signal to your mobile phone to do things like play Next or Previous song / Play or Pause , 

so we are just directing these signals to perform our desired tasks which are pretty limited for now like I've successfully managed to get it to swipe Left / Right and scroll Up / Down. Right now,

I'm using three available button controls on my earbuds, so only three actions can be mapped at a time with my current setup. 

But worry not, I'll try to make combinations possible! >.<)

No root access required.


## Current status

This is an ongoing experiment. Some functionality is already working, but compatibility and additional actions are still being explored.

**Universal is the goal, not a compatibility guarantee.**

## Requirements

- Android 8.0 (API 26) or newer.
- Bluetooth earbuds that expose supported media-button events.
- Accessibility permission for gesture-based interactions.

## Building

```bash
git clone https://github.com/pr0phcy/universal-earbud-controller.git
cd universal-earbud-controller
```

Open the project in Android Studio and let Gradle handle the rest.

## Installation

Just want to try UEC?

1. Head over to the [Releases](https://github.com/pr0phcy/universal-earbud-controller/releases) page.
2. Download the latest APK.
3. Install it on your Android device.
4. Enable the required Accessibility permission.
5. Connect your Bluetooth earbuds and start experimenting!

*If you're building from source or want to contribute, you can clone this repository and open it in Android Studio.*

## Contributing

Found something interesting? Have an idea for another action? Contributions and experiments are welcome.

## License

MIT License. See [LICENSE](LICENSE).
