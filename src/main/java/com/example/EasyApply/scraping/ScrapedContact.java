package com.example.EasyApply.scraping;

import com.example.EasyApply.Data.CompanyDetailsRequest;

/** One email found on a company's website, with the company it belongs to. */
public record ScrapedContact(String email, CompanyDetailsRequest company) {
}
