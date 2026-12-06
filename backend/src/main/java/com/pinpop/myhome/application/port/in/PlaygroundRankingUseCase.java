package com.pinpop.myhome.application.port.in;

import java.util.UUID;

public interface PlaygroundRankingUseCase {
    enum Board { LEAGUE, TEN_WEEK, TEN_LAST_WEEK, TEN_ALL_TIME, RICH_WEEK, RICH_TOTAL }
    PlaygroundModels.Ranking ranking(UUID owner, Board board);
}
