package games.uno;

import core.Game;
import core.components.Deck;
import games.GameType;
import games.uno.actions.PlayCard;
import games.uno.cards.UnoCard;
import players.simple.RandomPlayer;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * A round boundary must consume exactly one turn per turn that was actually
 * played. setupRound plays the new round's opening card, and when that card is
 * Skip, Reverse or Draw it ends the opener's turn there; the round handler must
 * therefore close the previous turn itself and tell the caller not to advance
 * again. Before the fix the caller advanced anyway, so every new round resumed
 * one player later than the opening card leaves play.
 *
 * <p>The test drives one controlled round end rather than inferring it from
 * events, because the event stream alone cannot tell a phantom turn from a real
 * one: ACTION_TAKEN is published after the state has already moved on.</p>
 */
public class UnoRoundBoundaryTest {

    private static final int PLAYERS = 4;

    private static Game newGame(long seed) {
        Game game = GameType.Uno.createGameInstance(PLAYERS, seed);
        game.reset(List.of(new RandomPlayer(), new RandomPlayer(),
                new RandomPlayer(), new RandomPlayer()), seed);
        return game;
    }

    /** End one round by giving player 0 a single playable number card, then assert where play resumes. */
    @Test
    public void theNextRoundResumesWhereTheOpeningCardLeavesPlay() {
        int checked = 0;
        for (long seed = 0; seed < 20; seed++) {
            Game game = newGame(seed);
            UnoGameState state = (UnoGameState) game.getGameState();
            UnoForwardModel forwardModel = (UnoForwardModel) game.getForwardModel();

            // Controlled round end: player 0 holds one playable number card and it is their turn.
            state.setTurnOwner(0);
            Deck<UnoCard> hand = state.playerDecks.get(0);
            hand.clear();
            int number = state.isNumberCard(state.currentCard) ? state.currentCard.number : 5;
            hand.add(new UnoCard(UnoCard.UnoCardType.Number, state.currentColor, number));

            int roundsBefore = state.getRoundCounter();
            forwardModel.next(state, new PlayCard(hand.getComponentID(),
                    state.discardDeck.getComponentID(), 0));

            assertEquals("seed " + seed + ": the round did not end",
                    roundsBefore + 1, state.getRoundCounter());

            UnoCard opener = state.currentCard;
            int direction = state.getDirection();
            int expected = state.isNumberCard(opener)
                    ? state.getFirstPlayer()
                    : (state.getFirstPlayer() + direction + PLAYERS) % PLAYERS;
            assertEquals("seed " + seed + ": play resumed at the wrong player after a "
                            + opener.unoCardType + " opening card",
                    expected, state.getCurrentPlayer());
            checked++;
        }
        assertEquals(20, checked);
    }
}
