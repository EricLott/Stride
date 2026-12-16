# Running motivation experiments for Stride

December 2, 2026 · Product research and field-test brief

**First skill experiment: Call your split.** A runner says, “I think that kilometer was 6:20.” Stride answers, “6:27. Seven seconds off.” Someone who prefers a relaxed jog can win this game just as easily as someone training for a race. For a first test, show the result once in the recap. Make an in-ear reveal optional.

## What the research supports

- **Give people a reason to return that matters to them.** Researchers interviewed 20 new or returning runners 65 times. Ten stopped running, and ten kept running for six to twelve months. Personal goals, enjoyment, relationships and identity helped explain why some made room for running when life got busy. The sample was small and self-selected. A design implication for Stride is to let someone pick what makes today’s outing worthwhile. [McCormick and colleagues, Psychology of Sport and Exercise](https://www.sciencedirect.com/science/article/pii/S1469029223001395)
- **Take care with broken streaks.** Across seven studies, participants were more likely to continue when a log highlighted an intact streak. Offering a way to repair a streak reduced the difference. A comeback postcard is a Stride hypothesis inspired by this work. Its effect on runners still needs testing. [Silverman and Barasch, Journal of Consumer Research](https://academic.oup.com/jcr/article-abstract/49/6/1095/6623414)
- **Company and competition can help people show up.** In the STEP UP randomized trial, 602 adults tracked steps. All three social game groups increased activity relative to control during the 24-week intervention. Competition had the largest effect. The trial measured steps. It leaves open whether a social feature would improve 5K performance or help this runner. [STEP UP trial and follow-up, University of Pennsylvania](https://chti.upenn.edu/step-up)
- **An enjoyable activity can get someone out the door.** In a randomized gym study, people given gym-only access to audiobooks initially attended 51% more often than controls. The effect faded. A short companion story is worth testing for repeat use after the novelty wears off. [Milkman, Minson and Volpp, Management Science](https://doi.org/10.1287/mnsc.2013.1784)

## Hooks worth testing

| Order | What the runner experiences | What we would learn |
| --- | --- | --- |
| 1. Call your split | Opt in before a kilometer. Hide its time until the runner guesses. Show the actual split and absolute error. A pause, missing GPS segment or skipped guess voids that round. | Does the runner choose to play again? Does their typical error in seconds shrink over comparable runs? Stride already detects kilometer crossings. The prototype needs to retain that split and pair it with one guess. |
| 2. Trail postcards | A real first recorded distance or a return after time away earns a small illustrated card in the recap. Reopening history shows the same achievement. | Does the runner remember the moment or show someone the card? Can they explain why they earned it? Uses saved workouts and can work offline. |
| 3. Pick up the conversation | At the finish the runner can say, “Next run, ask me how the interview went.” At the next start, one tap or spoken request resumes that topic. The runner can see and delete the saved line. | Does the runner come back to that topic? Is it welcome in their ears? Save only a note they chose to carry forward. |
| 4. Scout’s next chapter | “Give me a minute of the trail mystery.” Scout tells one short scene. The next outing opens the next scene. A five-minute jog counts, and a missed week preserves the place. | After hearing the first two scenes, does the runner ask for a third? Play on request and give pace alerts priority. |
| 5. Team relay | Two people contribute one planned outing each to unlock a shared trail stop. Share a completion stamp by invitation. Keep pace, route and conversation private. | Does helping a friend bring people back? Try it with two testers manually before adding accounts or a social feed. |
| 6. Same loop, easier finish | After a run the runner names their loop and picks how it felt. On a repeat, the recap might say “Same loop, about the same time. You rated it easier today.” | Does the runner notice progress on a day without a personal best? Compare only runner-labeled repeats with similar distance. Show both observations and let the runner interpret hills, weather and company. |

## Field test

### Expedition playtests and ideas for later runs

1. **River to the Aurora, local prototype.** A runner opts into a folding print. Time from saved outings uncovers three stops. Each stop contains a character and one short field note. The phone sizes the stops from recent run duration. Ask the runner after the first reveal which character they found, and see if they open a later stop without a reminder. The art is generated once for the build. Playing has no inference cost.
2. **Call it before the bell.** The runner asks for a blind kilometer and predicts the split by feel. The app can score the guess against accepted distance and active time. A decision model could pick between a rematch and a quiet finish after the runner requests another round. Try one rule-based round first. Check voluntary replays and time error over comparable rounds.
3. **A souvenir you can hear.** At the finish, turn each valid kilometer split into one bar of a short instrumental riff. Similar splits repeat the rhythm, and the last bar resolves. The runner can replay it or compare two named loops. Generate it locally from tempo and a small fixed set of notes. Test whether the runner recognizes the steadier of two runs by ear.
4. **Leave a clue for your future self.** After a run, ask “What should Scout remember for our next chapter?” An optional small language model on the phone could turn the runner's chosen detail into two possible clues. The runner keeps one. On the next outing the clue becomes part of the fictional trail. Benchmark after-run latency, model size, and memory on the actual S23 before selecting a model. A small on-device model mapping natural language into bounded actions has an Android reference implementation. [Google AI Edge mobile actions example](https://ai.google.dev/gemma/docs/mobile-actions)

1. **On 0.16 today**, guess your current pace before asking Stride for it. Say “mark that” if the reveal feels fun, distracting or late. This previews the interaction. A current-pace reading and a completed kilometer split measure different things.
2. **For the next prototype**, play one completed-kilometer round and offer a second. Record the guess, actual split, absolute error, and whether the runner chooses another round. Keep spoken interruptions and voice delay alongside the score so a slow reply cannot masquerade as a disappointing game.
3. **Across the next few outings**, count voluntary replays and returns on days the runner intended to run. Judge pacing progress from comparable rounds with usable GPS. Treat this pilot as feedback on the interaction. A broader comparison with ordinary recaps would be needed to claim an effect on retention or skill.
