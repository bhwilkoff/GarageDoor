# What each screen is for

The format is the template's `docs/templates/SCREENS-template.md`. It covers the web page and Garage Agent's one screen.

## Home

Files: index.html, css/styles.css, design-tokens.json
Views: page index.html
From: open
For: find out what Garage Agent does, and get it onto an extra Android phone

| Element | Who | Came to | How often | Owner |
| --- | --- | --- | --- | --- |
| Download for Android | someone with a myQ door and a spare Android phone | start using this at my house | most visits | |
| The QR code | someone reading this on their iPhone or a computer | get this onto my other phone without typing anything | many visits | |
| Show me how | someone who wants to know what they are in for | get walked through all of it, one thing at a time | some visits | |
| Try it, the garage button on the drawn phone | someone who is not sure what this does yet | see what happens to the door before I install anything | some visits | |
| Get help | someone whose door stopped answering | tell somebody that mine stopped working | rarely | |

## Setup and health

Files: android-agent/app/src/main/java/org/humanshaped/garageagent/MainActivity.kt, android-agent/app/src/main/java/org/humanshaped/garageagent/Checklist.kt
Views: MainActivity
From: open
For: get the door working in Apple Home, and see whether it still is

| Element | Who | Came to | How often | Owner |
| --- | --- | --- | --- | --- |
| The door, and when it was last checked | someone whose door did something odd | find out if this phone still knows what the door is doing | most visits | |
| The one step at the top, with its button | someone setting this up on an extra phone | be told what to do next | most visits | |
| The seven steps | someone partway through | see how much is left, and what is already finished | many visits | |
| Get help | someone who is stuck | tell somebody what went wrong | rarely | |
| Show log | whoever is looking into a problem | read what happened and when | rarely | |
