-- Wpłaty netto do portfela: jedna suma na walutę (PLN, USD), wpisywana ręcznie przez
-- PUT /api/portfolio/deposits/{currency}. Prod działa na ddl-auto: validate, więc ten skrypt
-- trzeba uruchomić PRZED wdrożeniem jarki, która zna encję DepositEntity.
CREATE TABLE portfolio_deposit
(
    currency   VARCHAR(3) PRIMARY KEY CHECK (currency IN ('USD', 'PLN')),
    amount     NUMERIC(20, 2)           NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
