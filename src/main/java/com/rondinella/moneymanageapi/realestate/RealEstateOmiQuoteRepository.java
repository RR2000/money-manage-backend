package com.rondinella.moneymanageapi.realestate;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** the OMI quotes of the properties */
@Hidden
public interface RealEstateOmiQuoteRepository extends JpaRepository<RealEstateOmiQuote, Long> {
  List<RealEstateOmiQuote> findByRealEstateId(Long realEstateId);

  Optional<RealEstateOmiQuote> findByRealEstateIdAndYearAndHalf(Long realEstateId, int year, int half);
}
